package org.groovedl.server

import android.content.Context
import java.util.UUID

class PortableDraft internal constructor(val id:String,val revision:Long,val value:JsonValue) {
    override fun toString()="[portable draft]"
}
interface PortableDraftStore:AccountDraftEvidence {
    fun create(value:JsonValue):PortableDraft
    fun createFrom(id:String,revision:Long,value:JsonValue):PortableDraft
    fun replace(id:String,revision:Long,value:JsonValue):PortableDraft
    fun <T> withDraft(id:String,block:(PortableDraft)->T):T
}
/** Separate chunked FULL/WAL owner database; a lease excludes all its independent writers. */
class SQLitePortableDrafts(context:Context,private val access:ResourceAccess):PortableDraftStore,AutoCloseable {
    private val storage=SQLiteResourceStorage.drafts(context)
    override val partition=access.partition
    private fun <T> tx(work:(ResourceTransaction)->T):T {
        access.check();need(access.partition==partition)
        return storage.transaction(partition,Resource.LIBRARY,{commit->access.commit({need(access.partition==partition)},commit)},work)
    }
    private fun read(t:ResourceTransaction,id:String,seen:Set<String> = emptySet()):PortableDraft {
        uuid4(id);need(id !in seen&&seen.size<128);val f=ExactJson.parse(t.get("draft/$id")?:throw ResourceStopped(),3_100_000,4096).objectFields();keys(f,"revision","value")
        val v=f.required("value").objectFields();if("parent_id" in v)need(read(t,v.string("parent_id"),seen+id).revision==v.long("parent_revision"))
        return PortableDraft(id,ExactJson.int64(f.required("revision"),true),f.required("value"))
    }
    private fun write(t:ResourceTransaction,id:String,revision:Long,value:JsonValue):PortableDraft {
        val frozen=ExactJson.parse(bytes(value),3_100_000,4096);need(!PortableMetadata.sensitive(frozen)&&bytes(frozen).size<=33554432)
        t.get("draft/$id")?.let{old->val prior=ExactJson.parse(old,3_100_000,4096).objectFields();t.put("draft-history/$id/${prior.long("revision")}",old)}
        t.put("draft/$id",ExactJson.encode(ExactJson.obj("revision" to jlong(revision),"value" to frozen)))
        return PortableDraft(id,revision,frozen)
    }
    override fun create(value:JsonValue):PortableDraft=tx{write(it,UUID.randomUUID().toString(),1,value)}
    override fun createFrom(id:String,revision:Long,value:JsonValue):PortableDraft=tx{t->need(read(t,id).revision==revision);write(t,UUID.randomUUID().toString(),1,value)}
    override fun replace(id:String,revision:Long,value:JsonValue):PortableDraft=tx{t->need(read(t,id).revision==revision);write(t,id,Math.addExact(revision,1),value)}
    override fun <T> withDraft(id:String,block:(PortableDraft)->T):T=tx{block(read(it,id))}
    override fun <T> withLease(block:(()->JsonValue)->T):T=tx{t->
        val values=JsonValue.Arr((t.names("draft/")+t.names("draft-history/")).map{ExactJson.parse(t.get(it)!!,3_100_000,4096).objectFields().required("value")})
        block{values}
    }
    override fun close()=storage.close()
}
/** Explicit durable edit intent. C owns its independent wire operation; this owner never sends HTTP. */
class PortableTasteEditor(private val engine:ResourceEngine,private val drafts:PortableDraftStore) {
    init {need(engine.partition==drafts.partition)}
    private fun editable(base:RemoteRecord,edits:Map<String,FieldEdit>):TasteDraft=TasteDraft.edit(base,edits)
    fun reviewEdit(base:RemoteRecord,edits:Map<String,FieldEdit>):PortableDraft {
        val d=editable(base,edits)
        return drafts.create(ExactJson.obj("base" to d.base.json(),"local" to d.local,"fields" to JsonValue.Arr(d.fields.sorted().map(ExactJson::text)),"operation" to ExactJson.text(UUID.randomUUID().toString()),"conversion" to jbool(false)))
    }
    fun reviewConversion(base:RemoteRecord,confirmed:Boolean):PortableDraft {
        need(confirmed&&!base.deleted&&!base.quarantined&&base.kind in setOf("profile","preferences"))
        val local=LegacyTasteConversion.build(base.metadata,base.kind=="profile",true)
        return drafts.create(ExactJson.obj("base" to base.json(),"local" to local,"fields" to JsonValue.Arr(emptyList()),"operation" to ExactJson.text(UUID.randomUUID().toString()),"conversion" to jbool(true)))
    }
    fun reviewDeletion(base:RemoteRecord,confirmed:Boolean):PortableDraft {
        need(confirmed&&base.kind=="profile"&&!base.deleted&&!base.quarantined&&base.metadata.objectFields()["schema_version"]==jlong(1))
        return drafts.create(ExactJson.obj("base" to base.json(),"local" to ExactJson.obj(),"deleted" to jbool(true),"fields" to JsonValue.Arr(emptyList()),"operation" to ExactJson.text(UUID.randomUUID().toString()),"conversion" to jbool(false)))
    }
    fun reviewNew(key:String,kind:String,metadata:JsonValue):PortableDraft {
        val r=if(kind=="profile")Resource.PROFILES else Resource.LIBRARY
        need(kind in setOf("profile","preferences"));WireMutation(key,kind,0,false,metadata).validate(r,null)
        return drafts.create(ExactJson.obj("base" to JsonValue.Null,"key" to ExactJson.text(key),"kind" to ExactJson.text(kind),"local" to metadata,"fields" to JsonValue.Arr(metadata.objectFields().keys.sorted().map(ExactJson::text)),"operation" to ExactJson.text(UUID.randomUUID().toString()),"conversion" to jbool(false)))
    }
    fun prepare(id:String,reviewedRevision:Long,confirmed:Boolean)=drafts.withDraft(id){draft->
        need(confirmed&&draft.revision==reviewedRevision&&drafts.partition==engine.partition)
        val f=draft.value.objectFields();val baseJson=f.required("base")
        val kind=if(baseJson===JsonValue.Null)f.string("kind")else baseJson.objectFields().string("kind")
        val key=if(baseJson===JsonValue.Null)f.string("key")else baseJson.objectFields().string("key")
        val r=if(kind=="profile")Resource.PROFILES else Resource.LIBRARY
        val owner=object:ReviewedSource {override fun <T> withLease(block:(()->Boolean)->T):T=block{drafts.partition==engine.partition}}
        val intent=ApprovedResourceIntent(f.string("operation"),draft.revision,key,kind,f["deleted"]?.boolean()?:false,f.required("local"),draft.id,f.bool("conversion"))
        if("previous" in f)engine.reconcile(r,f.string("previous"),intent,baseJson,true,owner)
        else engine.prepare(r,intent,owner,baseJson) // Observed base is checked INSIDE C's writer transaction.
    }
    /** Repeated conflict retains original B/L and requires a NEW explicit reviewed draft. */
    fun reviewConflict(id:String,remote:RemoteRecord):TasteMerge=drafts.withDraft(id){draft->
        val f=draft.value.objectFields();need(!f.bool("conversion")&&f["deleted"]!=jbool(true));val base=f.required("base");val r=if(remote.kind=="profile")Resource.PROFILES else Resource.LIBRARY
        val b=RemoteRecord.parse(r,base);val l=f.required("local").objectFields();val fields=array(f.required("fields")).map{it.string()}.toSet()
        val edits=fields.associateWith{if(it in l)FieldEdit.Set(l.getValue(it))else FieldEdit.Remove}
        TasteDraft.edit(b,edits).reconcile(remote)
    }
    /** A delete conflict is a new delete decision, never an ordinary field merge. */
    fun reviewDeletionConflict(id:String,remote:RemoteRecord,confirmed:Boolean):PortableDraft {
        need(confirmed)
        return drafts.withDraft(id){draft->
            val f=draft.value.objectFields();need(f["deleted"]==jbool(true)&&!f.bool("conversion"))
            val old=RemoteRecord.parse(Resource.PROFILES,f.required("base"))
            need(remote.key==old.key&&remote.kind==old.kind&&remote.revision>old.revision&&!remote.deleted&&!remote.quarantined&&remote.metadata.objectFields()["schema_version"]==jlong(1))
            PortableMetadata.author(remote.metadata,true,remote.metadata)
            // createFrom runs after this owner lease; it repeats parent-revision CAS atomically.
            draft
        }.let{draft->drafts.createFrom(id,draft.revision,ExactJson.obj("base" to remote.json(),"local" to ExactJson.obj(),"deleted" to jbool(true),"fields" to JsonValue.Arr(emptyList()),"operation" to ExactJson.text(UUID.randomUUID().toString()),"conversion" to jbool(false),"previous" to draft.value.objectFields().required("operation"),"parent_id" to ExactJson.text(id),"parent_revision" to jlong(draft.revision)))}
    }
    fun reviewReconciliation(id:String,remote:RemoteRecord,confirmed:Boolean):PortableDraft {
        need(confirmed)
        val snapshot=drafts.withDraft(id){it}
        val merge=reviewConflict(id,remote);need(merge.conflicts.isEmpty()&&merge.merged!=null)
        return drafts.createFrom(id,snapshot.revision,ExactJson.obj("base" to merge.remote.json(),"local" to merge.merged!!,"fields" to snapshot.value.objectFields().required("fields"),"operation" to ExactJson.text(UUID.randomUUID().toString()),"conversion" to jbool(false),"previous" to snapshot.value.objectFields().required("operation"),"parent_id" to ExactJson.text(id),"parent_revision" to jlong(snapshot.revision)))
    }

}
object TasteAuthoring {
    fun profile(name:String,artistRules:List<JsonValue>,genreRules:List<JsonValue>,notes:String?=null):JsonValue {
        val f=linkedMapOf("schema_version" to jlong(1),"name" to ExactJson.text(name),"artist_rules" to JsonValue.Arr(artistRules),"genre_rules" to JsonValue.Arr(genreRules))
        if(notes!=null)f["notes"]=ExactJson.text(notes)
        val v=ExactJson.parse(bytes(JsonValue.Obj(f)));PortableMetadata.author(v,true);need(compactMetadataBytes(v)<=32768);return v
    }
    fun preferences(provider:String?=null,quality:String?=null):JsonValue {
        val f=linkedMapOf<String,JsonValue>("schema_version" to jlong(1));provider?.let{f["provider_preference"]=ExactJson.text(it)};quality?.let{f["quality_intent"]=ExactJson.text(it)}
        return JsonValue.Obj(f).also{PortableMetadata.author(it,false)}
    }
}
