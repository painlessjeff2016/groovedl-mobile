package org.groovedl.server

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PhaseDStorageTest {
    private val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","synthetic-D","00000000-0000-4000-8000-000000000011")
    private fun context():Context {val c=InstrumentationRegistry.getInstrumentation().targetContext;val root=File(c.noBackupFilesDir,"phase-d-"+UUID.randomUUID()).apply{mkdirs()};return object:ContextWrapper(c){override fun getNoBackupFilesDir()=root}}
    private fun caps():Capabilities {
        val raw=InstrumentationRegistry.getInstrumentation().context.assets.open("phase-d/capabilities-response.json").use{it.readBytes()};return Capabilities.parse(ExactJson.parse(raw))
    }
    private inner class Access:ResourceAccess {
        override val partition=p
        var active=true;var beforeFinal:(()->Unit)?=null
        override fun check(){if(!active)throw StaleSession()}
        override fun commit(block:()->Unit){check();beforeFinal?.invoke();check();block()}
        override fun freeze(){active=false}
        override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?)=response(ExactJson.obj("changes" to JsonValue.Arr(emptyList()),"cursor" to jlong(path.substringAfter("after=","0").toLong()),"has_more" to jbool(false)))
        override fun exchangeD(route:PhaseDRoute,after:Long?,body:ByteArray?)=response(ExactJson.obj("changes" to JsonValue.Arr(emptyList()),"cursor" to jlong(after?:0),"has_more" to jbool(false)))
        fun response(value:JsonValue)=ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(p.deployment),"X-GrooveDL-Generation" to listOf(p.generation)),bytes(value))
    }
    @Test fun portableDraftLeaseExcludesSecondWriterAndPreservesLineageAfterReopen() {
        val c=context();val access=Access();val pool=Executors.newFixedThreadPool(2);val entered=CountDownLatch(1);val release=CountDownLatch(1)
        try {
            val a=SQLitePortableDrafts(c,access);val b=SQLitePortableDrafts(c,access)
            val draft=a.create(ExactJson.obj("safe" to ExactJson.text("original")))
            val child=a.createFrom(draft.id,draft.revision,ExactJson.obj("parent_id" to ExactJson.text(draft.id),"parent_revision" to jlong(draft.revision),"safe" to ExactJson.text("child")))
            val leased=pool.submit{a.withDraft(draft.id){entered.countDown();check(release.await(10,TimeUnit.SECONDS))}}
            assertTrue(entered.await(10,TimeUnit.SECONDS));val edited=pool.submit<PortableDraft>{b.replace(draft.id,draft.revision,ExactJson.obj("safe" to ExactJson.text("newer")))}
            try{edited.get(150,TimeUnit.MILLISECONDS);fail("Draft writer crossed lease")}catch(_:java.util.concurrent.TimeoutException){}
            release.countDown();leased.get(10,TimeUnit.SECONDS);edited.get(10,TimeUnit.SECONDS);a.close();b.close()
            SQLitePortableDrafts(c,access).use{reopened->
                assertEquals(2L,reopened.withDraft(draft.id){it.revision});try{reopened.withDraft(child.id){fail()};fail()}catch(_:ProtocolFailure){}
                reopened.withLease{read->val values=array(read());assertTrue(values.any{it.objectFields()["safe"]==ExactJson.text("original")});assertEquals(3,values.size)}
            }
        }finally{release.countDown();pool.shutdownNow();c.noBackupFilesDir.deleteRecursively()}
    }
    @Test fun observedBaseAndConversionUseActualCWriterAndDurableDraftOwner() {
        val c=context();val access=Access();val cap=caps()
        try {
            SQLiteResourceStorage(c).use{storage->
                val e=ResourceEngine(access,storage,cap);e.bootstrap(4)
                val legacy=RemoteRecord("p:1","profile",7,false,ExactJson.obj("name" to ExactJson.text("Old"),"artists" to JsonValue.Arr(listOf(ExactJson.text("Unresolved artist"))),"opaque" to ExactJson.obj("number" to JsonValue.Num("9007199254740993"))))
                storage.transaction(p,Resource.PROFILES,{it()}){it.put("remote/${legacy.key}",ExactJson.encode(legacy.json()))}
                SQLitePortableDrafts(c,access).use{drafts->
                    val editor=PortableTasteEditor(e,drafts);val draft=editor.reviewConversion(legacy,true)
                    storage.transaction(p,Resource.PROFILES,{it()}){it.put("remote/${legacy.key}",ExactJson.encode(RemoteRecord(legacy.key,"profile",8,false,legacy.metadata).json()))}
                    try{editor.prepare(draft.id,draft.revision,true);fail("Blindly rebased conversion")}catch(_:ProtocolFailure){}
                    assertTrue(e.retained(Resource.PROFILES).isEmpty())
                    storage.transaction(p,Resource.PROFILES,{it()}){it.put("remote/${legacy.key}",ExactJson.encode(legacy.json()))}
                    editor.prepare(draft.id,draft.revision,true);val frozen=e.retained(Resource.PROFILES).single().objectFields().required("mutation").objectFields();assertEquals(jbool(true),frozen.required("convert_legacy"));assertEquals(7L,frozen.long("base_revision"))
                }
            }
            SQLiteResourceStorage(c).use{storage->val row=ResourceEngine(access,storage,cap).retained(Resource.PROFILES).single().objectFields();assertTrue(row.required("intent").objectFields().bool("convert_legacy"))}
        }finally{c.noBackupFilesDir.deleteRecursively()}
    }
    @Test fun historyMappingAndHydrationRemainIndependentThroughNativeReopenAndFailure() {
        val c=context();val access=Access();val cap=caps();val source=MediaRef("youtube","track","AAAAAAAAAAA");val target=MediaRef("tido","track","Opaque:ABC")
        val event=ListeningEvent.measured("00000000-0000-4000-8000-000000000055",p.generation,target,1000,30000,null)
        val owner=object:ReviewedSource{override fun <T> withLease(block:(()->Boolean)->T):T=block{true}}
        try {
            SQLiteResourceStorage(c).use{s->
                ResourceEngine(access,s,cap).bootstrap(4);val mapping=MappingEngine(access,s,cap);mapping.pullPage();mapping.prepare(MappingIntent(source,target,0),"provider",owner,true)
                val history=HistoryEngine(access,s,cap,now={1000});history.pullPage();history.enqueue(event,owner)
                val cache=HistoryCatalogueCache(access,s);cache.put(Recording(target,"Title",listOf("Artist")),"provider",owner);cache.evict(target)
                assertEquals(1,history.events().size);assertTrue(cache.read("provider").isEmpty())
                access.beforeFinal={access.active=false};try{history.delete(event.id,true);fail()}catch(_:StaleSession){};access.beforeFinal=null;access.active=true
            }
            SQLiteResourceStorage(c).use{s->
                val h=HistoryEngine(access,s,cap,now={1000});assertTrue(StructuralJson.equal(event.json(),h.events().single().json()));assertNotNull(MappingEngine(access,s,cap).pending(source));assertTrue(HistoryCatalogueCache(access,s).read("provider").isEmpty())
                h.delete(event.id,true);assertTrue(h.events().isEmpty());assertEquals("delete",h.pending(event.id)!!.objectFields().string("kind"))
            }
        }finally{c.noBackupFilesDir.deleteRecursively()}
    }
    @Test fun draftOwnerCCommitAndActualKeystoreRevisionFenceSerializeEditsAndRevocation() {
        for(revoke in listOf(false,true)) {
            val c=context();val cap=caps();val alias="groovedl.server.phase-d."+UUID.randomUUID()
            val vault=AtomicCredentialVault(PrivateAtomicBlob(File(c.noBackupFilesDir,"vault")),AndroidCredentialCipher(alias))
            val transport=object:ServerTransport {
                override fun execute(r:ServerRequest):ServerResponse {
                    val value=when(r.path){
                        "/api/v1/dataset"->ExactJson.obj("deployment_id" to ExactJson.text(p.deployment),"generation" to ExactJson.text(p.generation))
                        "/api/v1/capabilities"->ExactJson.parse(InstrumentationRegistry.getInstrumentation().context.assets.open("phase-d/capabilities-response.json").use{it.readBytes()})
                        "/api/v1/login"->ExactJson.obj("token" to ExactJson.text("a".repeat(64)),"user_id" to ExactJson.text(p.account),"device_id" to ExactJson.text(p.generation),"session_kind" to ExactJson.text("app"),"expires_at" to JsonValue.Null)
                        "/api/v1/me"->ExactJson.obj("id" to ExactJson.text(p.account),"device_id" to ExactJson.text(p.generation),"username" to ExactJson.text("Example"),"role" to ExactJson.text("user"))
                        else->ExactJson.obj("changes" to JsonValue.Arr(emptyList()),"cursor" to jlong(0),"has_more" to jbool(false))
                    }
                    return ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(p.deployment),"X-GrooveDL-Generation" to listOf(p.generation)),bytes(value))
                }
            }
            val manager=ServerSessionManager(vault,transport);manager.login(p.origin,p.deployment,true,LoginInput("Example","synthetic-password","Test"))
            val other=ServerSessionManager(vault,transport);val captured=manager.isolatedResourceAccess()
            val checked=CountDownLatch(1);val resume=CountDownLatch(1);val held=CountDownLatch(1);val release=CountDownLatch(1)
            var armed=false;var calls=0
            val a=object:ResourceAccess by captured {override fun commit(afterWait:()->Unit,block:()->Unit)=captured.commit({afterWait();if(armed&&++calls==2){checked.countDown();check(resume.await(10,TimeUnit.SECONDS))}},block)}
            val pool=Executors.newFixedThreadPool(3)
            try {
                SQLiteResourceStorage(c).use{store->SQLitePortableDrafts(c,a).use{drafts->SQLitePortableDrafts(c,Access()).use{editor->
                    val e=ResourceEngine(a,store,cap);e.bootstrap(4);val draft=drafts.create(ExactJson.obj("safe" to ExactJson.text("reviewed")));armed=true
                    val prepared=pool.submit<Throwable?>{try{drafts.withDraft(draft.id){v->val owner=object:ReviewedSource {override fun <T> withLease(block:(()->Boolean)->T):T=block{v.revision==1L}}
                        e.prepare(Resource.PROFILES,ApprovedResourceIntent(UUID.randomUUID().toString(),v.revision,"p:new","profile",false,TasteAuthoring.profile("New",emptyList(),emptyList()),v.id),owner,JsonValue.Null)};null}catch(error:Throwable){error}}
                    assertTrue(checked.await(10,TimeUnit.SECONDS))
                    if(revoke){assertTrue(other.logout(false).localComplete);resume.countDown();assertTrue(prepared.get(10,TimeUnit.SECONDS) is StaleSession)}
                    else {
                        val holder=pool.submit{vault.withRevision(1){held.countDown();check(release.await(10,TimeUnit.SECONDS))}};assertTrue(held.await(10,TimeUnit.SECONDS));resume.countDown()
                        val edited=pool.submit{editor.replace(draft.id,1,ExactJson.obj("safe" to ExactJson.text("newer")))}
                        try{edited.get(150,TimeUnit.MILLISECONDS);fail("Local owner crossed vault wait")}catch(_:java.util.concurrent.TimeoutException){}
                        release.countDown();holder.get(10,TimeUnit.SECONDS);assertNull(prepared.get(10,TimeUnit.SECONDS));edited.get(10,TimeUnit.SECONDS)
                    }
                    val inspected=ResourceEngine(Access(),store,cap).retained(Resource.PROFILES)
                    assertEquals(if(revoke)0 else 1,inspected.size)
                    if(!revoke)assertEquals(2L,editor.withDraft(draft.id){it.revision})
                }}}
            }finally{release.countDown();resume.countDown();pool.shutdownNow();java.security.KeyStore.getInstance("AndroidKeyStore").apply{load(null);deleteEntry(alias)};c.noBackupFilesDir.deleteRecursively()}
        }
    }

}
