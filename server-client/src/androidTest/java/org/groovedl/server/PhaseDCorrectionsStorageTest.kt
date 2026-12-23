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

@RunWith(AndroidJUnit4::class)
class PhaseDCorrectionsStorageTest {
    private val old=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","synthetic-corrections","00000000-0000-4000-8000-000000000011")
    private val fresh=old.copy(generation="00000000-0000-4000-8000-000000000099")
    private fun context():Context {val b=InstrumentationRegistry.getInstrumentation().targetContext;val f=File(b.noBackupFilesDir,"D-corrections-"+UUID.randomUUID()).apply{mkdirs()};return object:ContextWrapper(b){override fun getNoBackupFilesDir()=f}}
    private fun caps()=Capabilities.parse(ExactJson.parse(InstrumentationRegistry.getInstrumentation().context.assets.open("phase-d/capabilities-response.json").use{it.readBytes()}))
    private inner class Access(override val partition:PartitionKey=old):ResourceAccess {
        var reply:((Resource,String,String,ByteArray?)->JsonValue)?=null
        override fun check(){}
        override fun commit(block:()->Unit)=block()
        override fun freeze(){}
        fun response(value:JsonValue)=ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(partition.deployment),"X-GrooveDL-Generation" to listOf(partition.generation)),bytes(value))
        override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?)=response(reply?.invoke(resource,path,method,body)?:page())
        override fun exchangeD(route:PhaseDRoute,after:Long?,body:ByteArray?)=response(page(after=after?:0))
    }
    private fun page(rows:List<JsonValue> = emptyList(),after:Long=0)=ExactJson.obj("changes" to JsonValue.Arr(rows),"cursor" to jlong(rows.lastOrNull()?.objectFields()?.long("revision")?:after),"has_more" to jbool(false))
    private inline fun rejects(block:()->Unit){try{block();fail("Expected safe rejection")}catch(_:ProtocolFailure){}}
    @Test fun deletionConflictNeverBecomesEditAndExplicitNewDeleteRetainsEvidenceAfterReopen() {
        val c=context();val cap=caps();val a=Access();val base=RemoteRecord("p:delete","profile",7,false,TasteAuthoring.profile("Original",emptyList(),emptyList()));val remote=RemoteRecord(base.key,base.kind,8,false,TasteAuthoring.profile("Changed",emptyList(),emptyList()))
        var draftId="";var childId="";var original:JsonValue?=null
        try {
            SQLiteResourceStorage(c).use{s->val e=ResourceEngine(a,s,cap);e.bootstrap(4)
                val selection=RemoteRecord("active","selection",6,false,TasteEvaluation.selection(null,base.key))
                s.transaction(old,Resource.PROFILES,{it()}){it.put("remote/${base.key}",ExactJson.encode(base.json()));it.put("remote/active",ExactJson.encode(selection.json()))}
                SQLitePortableDrafts(c,a).use{drafts->val editor=PortableTasteEditor(e,drafts);val draft=editor.reviewDeletion(base,true);draftId=draft.id;original=draft.value;editor.prepare(draft.id,draft.revision,true)
                    a.reply={_,_,method,_->if(method=="POST")ExactJson.obj("results" to JsonValue.Arr(listOf(ExactJson.obj("key" to ExactJson.text(base.key),"status" to ExactJson.text("conflict"),"current" to remote.json()))))else page(listOf(remote.json()))}
                    e.pushOne(Resource.PROFILES);val before=e.retained(Resource.PROFILES)
                    rejects{editor.reviewConflict(draft.id,remote)};rejects{editor.reviewReconciliation(draft.id,remote,true)}
                    for(bad in listOf(RemoteRecord(base.key,"profile",8,true,ExactJson.obj()),RemoteRecord(base.key,"profile",8,false,JsonValue.Null,true),RemoteRecord(base.key,"profile",8,false,ExactJson.obj("schema_version" to jlong(2)))))rejects{editor.reviewDeletionConflict(draft.id,bad,true)}
                    assertEquals(ExactJson.encode(JsonValue.Arr(before)),ExactJson.encode(JsonValue.Arr(e.retained(Resource.PROFILES))))
                    e.pullPage(Resource.PROFILES)
                    val child=editor.reviewDeletionConflict(draft.id,remote,true);childId=child.id;assertTrue(child.value.objectFields().bool("deleted"));editor.prepare(child.id,child.revision,true)
                    assertTrue(e.retained(Resource.PROFILES).map{it.objectFields()}.single{it.string("state")=="ready"}.required("mutation").objectFields().bool("deleted"))
                    assertTrue(StructuralJson.equal(selection.json(),e.view(Resource.PROFILES,"active").remote!!.json())) // server journal, not local delete preparation, clears selection.
                }
            }
            SQLitePortableDrafts(c,a).use{d->assertTrue(StructuralJson.equal(original,d.withDraft(draftId){it.value}));assertTrue(d.withDraft(childId){it.value.objectFields().bool("deleted")})}
            SQLiteResourceStorage(c).use{s->assertEquals(2,ResourceEngine(a,s,cap).retained(Resource.PROFILES).size)}
        }finally{c.noBackupFilesDir.deleteRecursively()}
    }
    private fun bEvidence()=object:GenerationLocalEvidence {
        override val oldPartition=old;override val freshPartition=fresh
        override fun <T> withLease(block:(()->JsonValue)->T):T=block{ExactJson.obj("old" to JsonValue.Arr(listOf(ExactJson.text("synthetic reviewed ownership"))),"fresh" to JsonValue.Arr(emptyList()))}
    }
    @Test fun generationRecoveryReopensWithOldPendingDeletionAndDraftEvidenceWithoutReissue() {
        val c=context();val cap=caps();val a=Access();val b=Access(fresh);val source=MediaRef("youtube","track","AAAAAAAAAAA");var oldPending="";var draftId=""
        try {
            SQLiteResourceStorage(c).use{s->ResourceEngine(a,s,cap).bootstrap(4);val m=MappingEngine(a,s,cap);m.pullPage();m.prepare(MappingIntent(source,MediaRef("tido","track","original"),0),"old-provider",object:ReviewedSource{override fun <T> withLease(block:(()->Boolean)->T):T=block{true}},true)
                HistoryEngine(a,s,cap).delete(old.generation,true)
                oldPending=s.transaction(old,Resource.LIBRARY,{it()}){it.get("phase-d/mapping/pending/${source.id}")!!}
                SQLitePortableDrafts(c,a).use{draftId=it.create(ExactJson.obj("notes" to ExactJson.text("old reviewed draft"))).id}
                SQLiteGenerationEvidence(c,b,bEvidence()).use{local->val g=GenerationRecovery(old,b,s,cap,phaseD=local);g.begin(true);assertTrue(g.bootstrap(4));val review=g.review();assertTrue(review.differences.any{it.key.contains("mapping/pending")});assertTrue(review.differences.any{it.key.contains("history/deleted")});assertTrue(ExactJson.encode(review.localEvidence).contains(draftId))}
            }
            SQLiteResourceStorage(c).use{s->SQLiteGenerationEvidence(c,b,bEvidence()).use{local->
                val g=GenerationRecovery(old,b,s,cap,phaseD=local);val review=g.review();g.approve(review,true)
                s.transaction(old,Resource.LIBRARY,{it()}){assertEquals(oldPending,it.get("phase-d/mapping/pending/${source.id}"))}
                assertNull(MappingEngine(b,s,cap).pending(source));assertNull(HistoryEngine(b,s,cap).pending(old.generation))
            }}
        }finally{c.noBackupFilesDir.deleteRecursively()}
    }
    @Test fun freshPortableDraftOnlyStateBlocksGenerationBeginAndRemainsRecoverable() {
        val c=context();val a=Access(fresh)
        try {
            SQLitePortableDrafts(c,a).use{it.create(ExactJson.obj("notes" to ExactJson.text("unreviewed fresh draft")))}
            SQLiteResourceStorage(c).use{s->SQLiteGenerationEvidence(c,a,bEvidence()).use{local->rejects{GenerationRecovery(old,a,s,caps(),phaseD=local).begin(true)};assertNull(s.transaction(fresh,Resource.LIBRARY,{it()}){it.get("stage-id")})}}
            SQLitePortableDrafts(c,a).use{it.withLease{read->assertEquals(1,array(read()).size)}}
        }finally{c.noBackupFilesDir.deleteRecursively()}
    }
}
