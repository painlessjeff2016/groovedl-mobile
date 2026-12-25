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
class PhaseGRecoveryTest {
    private fun captured(m:ServerSessionManager)=ServerSessionManager::class.java.declaredMethods.single{it.name.startsWith("isolatedResourceAccess")}.apply{isAccessible=true}.invoke(m) as ResourceAccess
    private fun controller(a:PhaseEFixture.Client)=ManualFavourites(LocalMusicDatabase(a.context),a.manager,a.resources){captured(a.manager)}
    private fun row(id:String,title:String)=FavouriteProjection.catalogue(Row("track",id,title,"Synthetic G"))
    private val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","G_SYNTHETIC","00000000-0000-4000-8000-000000000011")
    private val fresh get()=p.copy(generation="00000000-0000-4000-8000-000000000099")
    private fun filterKeysForLegacy()=setOf("archive_version","source_entries","parent_source")
    private fun caps()=Capabilities.parse(ExactJson.parse(InstrumentationRegistry.getInstrumentation().context.assets.open("phase-d/capabilities-response.json").use{it.readBytes()}))
    private class Access(override val partition:PartitionKey):ResourceAccess {
        var final:((()->Unit)->Unit)?=null;var calls=0
        override fun check(){}
        override fun commit(block:()->Unit){final?.invoke(block)?:block()}
        override fun freeze(){}
        private fun response():ServerResponse{calls++;return ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(partition.deployment),"X-GrooveDL-Generation" to listOf(partition.generation)),"{\"changes\":[],\"cursor\":0,\"has_more\":false}".toByteArray())}
        override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?)=response()
        override fun exchangeD(route:PhaseDRoute,after:Long?,body:ByteArray?)=response()
    }
    private inline fun rejected(block:()->Unit){assertTrue(runCatching{block()}.isFailure)}
    @Test fun actualRestoreRetainsFChildrenArchivesAndSelectedEvidenceWithoutEcho(){
        val f=PhaseEFixture(phaseF=true);f.client("g-restore-a").use{a->f.client("g-restore-b",a.user,false).use{b->
            val c=controller(a);val d=controller(b);c.optIn(true);c.database.saveLibrary(LocalMusicDatabase.UNOWNED,"favorites",listOf(row("keep","Base keep"),row("server","Base server")))
            c.adopt(c.reviewOwnership(),true);d.optIn(true);c.dispatch(c.preview(true),true);c.project(c.preview(true),true);d.project(d.preview(true),true)
            c.database.saveLibrary(c.scope(),"favorites",c.owned().map{it.copy(title="Local "+it.id)});d.database.saveLibrary(d.scope(),"favorites",d.owned().map{it.copy(title="Remote "+it.id)});d.dispatch(d.preview(true),true);d.project(d.preview(true),true)
            c.acceptRemote(c.preview(true),"tido:track:server",true);c.reconcile(c.preview(true),"tido:track:keep",true,true) // ready child deliberately NOT sent
            val db=c.database;val oldScope=c.scope();val original=db.syncSnapshot(LocalMusicDatabase.UNOWNED,"favorites")!!;val oldState=db.syncState(oldScope);val operations=db.outbox(oldScope)
            assertEquals(2,operations.count{it.record.collection=="reconciliation"});val oldWires=a.engine.retained(Resource.FAVOURITES)
            f.command("backup");db.saveLibrary(oldScope,"favorites",c.owned()+row("after","After backup"))
            // Old immutable child remains; a later B edit must also be retained through restore.
            f.command("restore");rejected{c.preview(true)}
            a.manager.login(f.origin,a.partition.deployment,true,LoginInput(a.user,f.password,"G restored explicit login"))
            val access=captured(a.manager);val newScope=db.partition(access.partition);val bState=db.syncState(oldScope);val bOperations=db.outbox(oldScope);val bSnapshot=db.syncSnapshot(oldScope,"favorites")
            val before=f.command("digest").getString("digest")
            SQLiteGenerationEvidence(a.context,access,LocalGenerationSources(db,oldScope,newScope,a.partition,access.partition)).use{local->
                val g=GenerationRecovery(a.partition,access,a.resources,a.caps,phaseD=local);g.begin(true);assertTrue(g.bootstrap(20))
                val review=g.review();assertTrue(review.productEvidenceKeys.isNotEmpty());assertTrue(ExactJson.encode(review.localEvidence).contains("use-server"));assertTrue(ExactJson.encode(review.localEvidence).contains("keep-local"))
                assertTrue(review.differences.any{it.namespace=="phase-f"&&it.key.contains("accepted-server")})
                rejected{g.approve(review,true)};rejected{g.approveRetainingProduct(review,review.productEvidenceKeys.drop(1).toSet(),true)};rejected{g.approveRetainingProduct(review,review.productEvidenceKeys.toSet(),false)}
                // A fresh journal read invalidates the exact reviewed native version even if values match.
                ResourceEngine(access,a.resources,a.caps).pullPage(Resource.FAVOURITES)
                rejected{g.approveRetainingProduct(review,review.productEvidenceKeys.toSet(),true)}
                val current=g.review();g.approveRetainingProduct(current,current.productEvidenceKeys.toSet(),true)
            }
            assertEquals(before,f.command("digest").getString("digest"));assertEquals(bState,db.syncState(oldScope));assertEquals(bOperations,db.outbox(oldScope));assertEquals(bSnapshot,db.syncSnapshot(oldScope,"favorites"));assertEquals(original,db.syncSnapshot(LocalMusicDatabase.UNOWNED,"favorites"))
            assertNull(db.syncState(newScope));assertTrue(db.outbox(newScope).isEmpty());assertNull(db.syncSnapshot(newScope,"favorites"));assertEquals(oldState,bState)
            a.resources.transaction(a.partition,Resource.FAVOURITES,{it()}){assertEquals("1",it.get("frozen"))}
            val retained=a.resources.transaction(a.partition,Resource.FAVOURITES,{it()}){t->t.names("wire/").map{ExactJson.parse(t.get(it)!!)}}
            eqJson(JsonValue.Arr(oldWires),JsonValue.Arr(retained));assertTrue(operations.all{it in bOperations})
            db.close();val reopened=LocalMusicDatabase(a.context);assertEquals(bState,reopened.syncState(oldScope));assertTrue(reopened.outbox(newScope).isEmpty());reopened.close();d.database.close()
        }}
    }
    @Test fun productCheckpointChangesCannotPromoteOldConsentAndReopenNeedsExplicitSelection(){
        val context=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        try{var db=LocalMusicDatabase(context);val oldScope=db.partition(p);val newScope=db.partition(fresh)
            db.syncCheckpoint(oldScope,null,"{\"consent\":true,\"baseline\":[]}");val a=Access(fresh)
            SQLiteResourceStorage(context).use{store->SQLiteGenerationEvidence(context,a,LocalGenerationSources(db,oldScope,newScope,p,fresh)).use{e->
                val g=GenerationRecovery(p,a,store,caps(),phaseD=e);g.begin(true);g.bootstrap(10);val review=g.review()
                db.syncCheckpoint(oldScope,db.syncState(oldScope),"{\"consent\":false,\"baseline\":[]}");rejected{g.approveRetainingProduct(review,review.productEvidenceKeys.toSet(),true)}
            }};db.close();db=LocalMusicDatabase(context)
            SQLiteResourceStorage(context).use{store->SQLiteGenerationEvidence(context,a,LocalGenerationSources(db,oldScope,newScope,p,fresh)).use{e->
                val g=GenerationRecovery(p,a,store,caps(),phaseD=e);val review=g.review();assertEquals(listOf("local/old"),review.productEvidenceKeys);rejected{g.approve(review,true)}
                val calls=a.calls;g.approveRetainingProduct(review,review.productEvidenceKeys.toSet(),true);assertEquals(calls,a.calls)
                assertNull(db.syncState(newScope));assertTrue(db.outbox(newScope).isEmpty())
            }};db.close()
        }finally{context.dispose()}
    }
    @Test fun corruptMissingAndForeignDecisionEvidenceCannotBePromoted(){
        val f=PhaseEFixture(phaseF=true);f.client("g-corrupt").use{a->
            val c=controller(a);c.optIn(true);c.database.saveLibrary(LocalMusicDatabase.UNOWNED,"favorites",listOf(row("proof","Proof")));c.adopt(c.reviewOwnership(),true);c.dispatch(c.preview(true),true);c.project(c.preview(true),true)
            c.reconcile(c.preview(true),"tido:track:proof",true,true);val db=c.database;val old=c.scope();val next=a.partition.copy(generation="00000000-0000-4000-8000-000000000099");val target=db.partition(next)
            val child=db.outbox(old).single{it.record.collection=="reconciliation"};val header=jsonObject(child.record.payload);val source="favourite-decision/$old/${child.id}";val bytes=db.sourceBytes(source,header.text("evidence"))
            val foreign=db.partition(a.partition.copy(account="G_FOREIGN"));db.syncCheckpoint(foreign,null,"{\"private\":true}") // must not be read as this account's consent
            LocalGenerationSources(db,old,target,a.partition,next).withLease{assertFalse(ExactJson.encode(it()).contains("G_FOREIGN"))}
            fun native(work:(android.database.sqlite.SQLiteDatabase)->Unit){android.database.sqlite.SQLiteDatabase.openDatabase(LocalMusicDatabase.file(a.context).path,null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use(work)}
            native{it.execSQL("UPDATE source_chunks SET bytes=? WHERE source=?",arrayOf(byteArrayOf(0),source))}
            rejected{LocalGenerationSources(db,old,target,a.partition,next).withLease{it()}}
            native{it.execSQL("UPDATE source_chunks SET bytes=? WHERE source=?",arrayOf(bytes,source))}
            // An internally valid legacy archive must stay frozen, never receive invented occurrence proof.
            val legacy=ExactJson.encode(JsonValue.Obj((ExactJson.parse(bytes) as JsonValue.Obj).fields-filterKeysForLegacy())).toByteArray()
            val oldDigest=header.text("evidence");val legacyDigest=java.security.MessageDigest.getInstance("SHA-256").digest(legacy).joinToString(""){"%02x".format(it)}
            native{sql->
                sql.execSQL("UPDATE sources SET digest=? WHERE source=?",arrayOf(legacyDigest,source))
                sql.execSQL("UPDATE source_chunks SET digest=?,bytes=? WHERE source=?",arrayOf(legacyDigest,legacy,source))
                sql.execSQL("UPDATE outbox SET payload=? WHERE id=?",arrayOf(jsonEncode(header+mapOf("evidence" to jsonText(legacyDigest))),child.id))
            }
            rejected{LocalGenerationSources(db,old,target,a.partition,next).withLease{it()}}
            native{sql->
                sql.execSQL("UPDATE sources SET digest=? WHERE source=?",arrayOf(oldDigest,source))
                sql.execSQL("UPDATE source_chunks SET digest=?,bytes=? WHERE source=?",arrayOf(oldDigest,bytes,source))
                sql.execSQL("UPDATE outbox SET payload=? WHERE id=?",arrayOf(child.record.payload,child.id))
            }
            val entries=db.outboxEntries(old,child.id);assertTrue(entries.isNotEmpty());val occurrence=entries.first()
            native{it.execSQL("UPDATE outbox_entries SET payload=? WHERE operation=? AND id=?",arrayOf("{}",child.id,occurrence.id))}
            rejected{LocalGenerationSources(db,old,target,a.partition,next).withLease{it()}}
            native{it.execSQL("UPDATE outbox_entries SET payload=? WHERE operation=? AND id=?",arrayOf(occurrence.payload,child.id,occurrence.id))}
            val index="favourite-decision/$old/${header.text("review")}/${header.text("choice")}/${header.text("key")}"
            native{it.delete("meta","key=?",arrayOf(index))};rejected{LocalGenerationSources(db,old,target,a.partition,next).withLease{it()}}
            native{it.execSQL("INSERT INTO meta VALUES(?,?)",arrayOf(index,child.id))}
            val otherKey="tido:track:G_OTHER_SYNTHETIC";val otherIndex="favourite-decision/$old/${header.text("review")}/${header.text("choice")}/$otherKey"
            native{sql->sql.delete("meta","key=?",arrayOf(index));sql.execSQL("INSERT INTO meta VALUES(?,?)",arrayOf(otherIndex,child.id));sql.execSQL("UPDATE outbox SET payload=? WHERE id=?",arrayOf(jsonEncode(header+mapOf("key" to jsonText(otherKey))),child.id))}
            rejected{LocalGenerationSources(db,old,target,a.partition,next).withLease{it()}}
            native{sql->sql.delete("meta","key=?",arrayOf(otherIndex));sql.execSQL("INSERT INTO meta VALUES(?,?)",arrayOf(index,child.id));sql.execSQL("UPDATE outbox SET payload=? WHERE id=?",arrayOf(child.record.payload,child.id))}

            val parent=header.text("parent");val oldParent=db.operation(old,parent)!!
            native{it.execSQL("UPDATE outbox SET scope=? WHERE id=?",arrayOf(foreign,parent))};rejected{LocalGenerationSources(db,old,target,a.partition,next).withLease{it()}}
            native{it.execSQL("UPDATE outbox SET scope=? WHERE id=?",arrayOf(old,parent))};assertEquals(oldParent,db.operation(old,parent))
            LocalGenerationSources(db,old,target,a.partition,next).withLease{assertTrue(ExactJson.encode(it()).contains(child.id))}
            db.close()
        }
    }
    @Test fun retainOnlyPromotionKeepsBOwnerThroughFinalBackingFileWait(){
        val context=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext);val pool=Executors.newFixedThreadPool(3)
        val entered=CountDownLatch(1);val resume=CountDownLatch(1);val held=CountDownLatch(1);val release=CountDownLatch(1)
        try{val db=LocalMusicDatabase(context);val writer=LocalMusicDatabase(context);val old=db.partition(p);val next=db.partition(fresh);db.syncCheckpoint(old,null,"{\"consent\":true}")
            val a=Access(fresh);val file=PrivateAtomicBlob(File(context.noBackupFilesDir,"G synthetic vault"));val order=java.util.Collections.synchronizedList(mutableListOf<String>())
            SQLiteResourceStorage(context).use{store->SQLiteGenerationEvidence(context,a,LocalGenerationSources(db,old,next,p,fresh)).use{local->
                val g=GenerationRecovery(p,a,store,caps(),phaseD=local);g.begin(true);g.bootstrap(10);val review=g.review()
                a.final={commit->entered.countDown();check(resume.await(10,TimeUnit.SECONDS));file.locked{commit();order.add("commit")}}
                val promoting=pool.submit{g.approveRetainingProduct(review,review.productEvidenceKeys.toSet(),true)};assertTrue(entered.await(10,TimeUnit.SECONDS))
                val holder=pool.submit{file.locked{held.countDown();check(release.await(10,TimeUnit.SECONDS))}};assertTrue(held.await(10,TimeUnit.SECONDS));resume.countDown()
                val edit=pool.submit{writer.syncCheckpoint(old,writer.syncState(old),"{\"consent\":false}");order.add("edit")}
                try{edit.get(150,TimeUnit.MILLISECONDS);fail("Source edit crossed promotion") }catch(_:java.util.concurrent.TimeoutException){}
                release.countDown();holder.get(10,TimeUnit.SECONDS);promoting.get(10,TimeUnit.SECONDS);edit.get(10,TimeUnit.SECONDS);assertEquals("commit",order.first());a.final=null
                assertNull(db.syncState(next));assertTrue(db.outbox(next).isEmpty())
            }};db.close();writer.close()
        }finally{resume.countDown();release.countDown();pool.shutdownNow();context.dispose()}
    }
}
