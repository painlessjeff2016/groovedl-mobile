package org.groovedl.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PhaseDDraftEvidenceTest {
    private val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","synthetic-D-drafts","00000000-0000-4000-8000-000000000011")
    private fun caps()=Capabilities.parse(ExactJson.parse(InstrumentationRegistry.getInstrumentation().context.assets.open("phase-d/capabilities-response.json").use{it.readBytes()}))
    private fun exported()=ExactJson.obj("format" to JsonValue.Str("groovedl-personal-export"),"format_version" to JsonValue.Num("2"),"exported_at" to JsonValue.Str("synthetic"),*listOf("favourites","profiles","library","songs","media_mappings","listening_history").map{it to JsonValue.Arr(emptyList())}.toTypedArray())
    private inner class Access(override val partition:PartitionKey=p):ResourceAccess {
        var final:((()->Unit)->Unit)?=null
        override fun check(){}
        override fun commit(block:()->Unit){final?.invoke(block)?:block()}
        override fun freeze(){}
        private fun response(value:JsonValue)=ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(partition.deployment),"X-GrooveDL-Generation" to listOf(partition.generation)),ExactJson.encode(value).toByteArray())
        override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?)=response(page())
        override fun exchangeD(route:PhaseDRoute,after:Long?,body:ByteArray?)=response(if(route==PhaseDRoute.EXPORT)exported()else page())
        private fun page()=ExactJson.obj("changes" to JsonValue.Arr(emptyList()),"cursor" to JsonValue.Num("0"),"has_more" to JsonValue.Bool(false))
    }
    private inline fun rejected(block:()->Unit){try{block();fail("Expected rejection")}catch(e:ProtocolFailure){assertFalse(e.toString().contains("private-fixture-value"))}}
    @Test fun fullOccurrenceSnapshotsBlockSecretsIncludingOldOutboxAndRespectAccountScope() {
        for(collection in listOf("library","playlist")) {
            val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
            try {
                val db=LocalMusicDatabase(c);val scope=db.partition(p);val foreign=db.partition(p.copy(account="foreign"));val a=Access()
                val secret=Row("track","track","Title",opaque="{\"nested\":{\"accountToken\":\"private-fixture-value\"}}")
                db.saveLibrary(foreign,"favorites",listOf(secret)) // Foreign drafts cannot block this account.
                SQLiteResourceStorage(c).use{store->SQLitePortableDrafts(c,a).use{portable->
                    val evidence=CompositeAccountDraftEvidence(LocalPortableDrafts(db,scope,p),portable);val privacy=TastePrivacy(a,store,caps());var delivered=0
                    privacy.export(evidence){delivered++};assertEquals(1,delivered)
                    if(collection=="library")db.saveLibrary(scope,"favorites",listOf(secret))else db.replace(scope,"playlist","playlist-id","{}",listOf(LocalEntry(uuid(),secret.storageJson())))
                    assertTrue(db.outbox(scope).all{it.record.payload=="{}"})
                    rejected{privacy.export(evidence){fail("Secret occurrence bypassed scan")}}
                    // Clean current entries; the immutable OLD outbox occurrence still blocks.
                    if(collection=="library")db.saveLibrary(scope,"favorites",emptyList())else db.replace(scope,"playlist","playlist-id","{}",emptyList())
                    assertTrue(db.entries(scope,collection,if(collection=="library")"favorites"else"playlist-id").isEmpty())
                    rejected{privacy.export(evidence){fail("Old immutable draft omitted")}}
                    LocalPortableDrafts(db,scope,p).withLease{read->assertTrue(ExactJson.encode(read()).contains("accountToken"))}
                    assertEquals(1,delivered)
                }};db.close()
            }finally{c.dispose()}
        }
    }
    @Test fun compositeExportKeepsBAndPortableWritersOutsideFinalVaultFileWait() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext);val pool=Executors.newFixedThreadPool(4)
        val entered=CountDownLatch(1);val resume=CountDownLatch(1);val held=CountDownLatch(1);val release=CountDownLatch(1)
        try {
            val db=LocalMusicDatabase(c);val other=LocalMusicDatabase(c);val scope=db.partition(p);val a=Access();val plain=Access()
            val file=PrivateAtomicBlob(File(c.noBackupFilesDir,"synthetic-vault-file"));val order=java.util.Collections.synchronizedList(mutableListOf<String>())
            SQLiteResourceStorage(c).use{store->SQLitePortableDrafts(c,a).use{portable->SQLitePortableDrafts(c,plain).use{writer->
                val draft=portable.create(ExactJson.obj("notes" to JsonValue.Str("reviewed")))
                val evidence=CompositeAccountDraftEvidence(LocalPortableDrafts(db,scope,p),portable);val privacy=TastePrivacy(a,store,caps());var armed=true
                // Actual durable backing-file lock, unchanged identity; existing foundation tests cover managed Keystore revision checks.
                a.final={commit->if(armed){entered.countDown();check(resume.await(10,TimeUnit.SECONDS))};file.locked{commit()}}
                val exporting=pool.submit{privacy.export(evidence){order.add("delivered")}};assertTrue(entered.await(10,TimeUnit.SECONDS))
                val holder=pool.submit{file.locked{held.countDown();check(release.await(10,TimeUnit.SECONDS))}};assertTrue(held.await(10,TimeUnit.SECONDS));resume.countDown()
                val bEdit=pool.submit{other.saveLibrary(scope,"favorites",listOf(Row("track","later","Later")));order.add("B edit")}
                val draftEdit=pool.submit{writer.replace(draft.id,1,ExactJson.obj("notes" to JsonValue.Str("later")));order.add("draft edit")}
                for(edit in listOf(bEdit,draftEdit))try{edit.get(150,TimeUnit.MILLISECONDS);fail("Owner edit crossed export wait")}catch(_:java.util.concurrent.TimeoutException){}
                release.countDown();holder.get(10,TimeUnit.SECONDS);exporting.get(10,TimeUnit.SECONDS);bEdit.get(10,TimeUnit.SECONDS);draftEdit.get(10,TimeUnit.SECONDS)
                assertEquals("delivered",order.first());assertEquals(3,order.size);armed=false
            }}};db.close();other.close()
        }finally{resume.countDown();release.countDown();pool.shutdownNow();c.dispose()}
    }
    @Test fun generationEvidenceIncludesUnownedOwnershipAndBothDraftScopesAndBlocksStalePromotion() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext);val fresh=p.copy(generation="00000000-0000-4000-8000-000000000099")
        try {
            val db=LocalMusicDatabase(c);val oldScope=db.partition(p);val freshScope=db.partition(fresh);val id=uuid();val row=Row("track","actual","Original")
            db.recordHistory(LocalMusicDatabase.UNOWNED,id,row,1000,30000,null)
            val event=ListeningEvent.measured(id,db.installationId(),MediaRef("tido","track","actual"),1000,30000,null)
            db.reserveHistorySource(LocalMusicDatabase.UNOWNED,id,1,p,event,true)
            val a=Access(fresh);val owners=LocalGenerationSources(db,oldScope,freshScope,p,fresh)
            SQLiteResourceStorage(c).use{store->SQLiteGenerationEvidence(c,a,owners).use{evidence->
                val g=GenerationRecovery(p,a,store,caps(),phaseD=evidence);g.begin(true);assertTrue(g.bootstrap(4));val review=g.review()
                assertTrue(ExactJson.encode(review.localEvidence).contains(id))
                SQLitePortableDrafts(c,a).use{it.create(ExactJson.obj("notes" to JsonValue.Str("fresh explicitly edited draft")))}
                rejected{g.approve(review,true)};val freshReview=g.review();assertTrue(ExactJson.encode(freshReview.localEvidence).contains("fresh explicitly edited draft"));g.approve(freshReview,true)
            }}
            assertEquals(1L,db.get(LocalMusicDatabase.UNOWNED,"history",id)!!.revision);assertTrue(db.outbox(freshScope).isEmpty());db.close()
        }finally{c.dispose()}
    }
    @Test fun generationReviewAndPromotionHoldBothNativeOwnersAcrossUnchangedFileFence() {
        for(promote in listOf(false,true)) {
            val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext);val pool=Executors.newFixedThreadPool(4)
            val entered=CountDownLatch(1);val resume=CountDownLatch(1);val held=CountDownLatch(1);val release=CountDownLatch(1)
            try {
                val fresh=p.copy(generation="00000000-0000-4000-8000-000000000099");val a=Access(fresh);val db=LocalMusicDatabase(c);val writer=LocalMusicDatabase(c);val oldScope=db.partition(p);val freshScope=db.partition(fresh)
                val file=PrivateAtomicBlob(File(c.noBackupFilesDir,"synthetic-generation-vault"));val order=java.util.Collections.synchronizedList(mutableListOf<String>())
                SQLitePortableDrafts(c,Access()).use{oldDrafts->val draft=oldDrafts.create(ExactJson.obj("notes" to JsonValue.Str("old draft")))
                    SQLiteResourceStorage(c).use{store->SQLiteGenerationEvidence(c,a,LocalGenerationSources(db,oldScope,freshScope,p,fresh)).use{local->
                        val g=GenerationRecovery(p,a,store,caps(),phaseD=local);g.begin(true);g.bootstrap(4);val reviewed=g.review()
                        a.final={commit->entered.countDown();check(resume.await(10,TimeUnit.SECONDS));file.locked{commit();order.add("commit")}}
                        val operation=pool.submit<RecoveryReview?>{if(promote){g.approve(reviewed,true);null}else g.review()};assertTrue(entered.await(10,TimeUnit.SECONDS))
                        val holder=pool.submit{file.locked{held.countDown();check(release.await(10,TimeUnit.SECONDS))}};assertTrue(held.await(10,TimeUnit.SECONDS));resume.countDown()
                        val bEdit=pool.submit{writer.saveLibrary(oldScope,"favorites",listOf(Row("track","later","Later")));order.add("B edit")}
                        val draftEdit=pool.submit{oldDrafts.replace(draft.id,1,ExactJson.obj("notes" to JsonValue.Str("new draft")));order.add("draft edit")}
                        for(edit in listOf(bEdit,draftEdit))try{edit.get(150,TimeUnit.MILLISECONDS);fail("D generation owner crossed file fence")}catch(_:java.util.concurrent.TimeoutException){}
                        release.countDown();holder.get(10,TimeUnit.SECONDS);val result=operation.get(10,TimeUnit.SECONDS);bEdit.get(10,TimeUnit.SECONDS);draftEdit.get(10,TimeUnit.SECONDS)
                        assertEquals(listOf("commit","commit"),order.take(2));a.final=null
                        if(!promote){rejected{g.approve(result!!,true)};g.approve(g.review(),true)}
                        assertEquals(2L,oldDrafts.withDraft(draft.id){it.revision})
                    }}
                };db.close();writer.close()
            }finally{resume.countDown();release.countDown();pool.shutdownNow();c.dispose()}
        }
    }

}
