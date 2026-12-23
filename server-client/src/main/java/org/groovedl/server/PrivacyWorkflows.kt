package org.groovedl.server

import java.util.UUID

interface AccountDraftEvidence:RecoveryEvidence {val partition:PartitionKey}
/** B (including occurrence snapshots) -> portable owner -> C -> vault -> state.
 * Both owners are mandatory, even when their current snapshots are empty.
 */
class CompositeAccountDraftEvidence(private val local:AccountDraftEvidence,private val portable:PortableDraftStore):AccountDraftEvidence {
    override val partition=local.partition
    init {need(portable.partition==partition)}
    override fun <T> withLease(block:(()->JsonValue)->T):T=local.withLease{readLocal->portable.withLease{readPortable->
        fun read():JsonValue {
            need(local.partition==partition&&portable.partition==partition)
            val value=ExactJson.obj("local" to readLocal(),"portable" to readPortable())
            need(bytes(value).size<=20971520);return value
        }
        block(::read)
    }}
}
class SanitizeReview internal constructor(internal val marker:RemoteRecord,internal val resource:Resource,internal val nonce:String) {
    override fun toString()="[sanitization review: current record only, not physical erasure]"
}
class TastePrivacy(private val access:ResourceAccess,storage:ResourceStorage,c:Capabilities) {
    private val state=PhaseDStorage(access,storage,"privacy");private val api=PhaseDApi(access,c)
    private fun call(route:PhaseDRoute,value:JsonValue?=null):JsonValue=try{api.call(route,value)}catch(e:ResourceReset){state.freeze();throw e}
    private fun marker(t:PhaseDStorage.Tx,r:Resource,k:String):RemoteRecord {
        val value=retainedRemote(t.raw.at(state.partition,r),r,"remote/$k")?:throw ResourceStopped()
        need(value.quarantined&&!value.deleted&&((r==Resource.PROFILES&&value.kind=="profile"&&k!="active")||(r==Resource.LIBRARY&&value.kind=="preferences"&&k=="settings")))
        return value
    }
    fun reviewSanitize(resource:Resource,key:String):SanitizeReview=state.tx{t->
        need(t.raw.at(state.partition,resource).get("needs-pull")==null&&t.raw.at(state.partition,resource).get("bootstrap")=="1")
        val row=marker(t,resource,key);val nonce=UUID.randomUUID().toString()
        t.put("review/$nonce",ExactJson.obj("resource" to ExactJson.text(resource.path),"marker" to row.json(),"state" to ExactJson.text("review")))
        SanitizeReview(row,resource,nonce)
    }
    /** One transmission. Uncertainty/conflict/malformed response all require refresh and new review. */
    fun sanitize(review:SanitizeReview,confirmed:Boolean) {
        need(confirmed)
        state.tx{t->
            val saved=t.value("review/${review.nonce}")!!.objectFields();need(saved.string("state")=="review"&&saved.string("resource")==review.resource.path&&StructuralJson.equal(saved.required("marker"),review.marker.json()))
            need(StructuralJson.equal(marker(t,review.resource,review.marker.key).json(),review.marker.json()))
            t.put("review/${review.nonce}",JsonValue.Obj(saved+("state" to ExactJson.text("sending"))))
            // Invalidate outstanding C pages before dispatch; acknowledgement does not satisfy refresh.
            val r=t.raw.at(state.partition,review.resource);r.put("refresh-epoch",Math.addExact(resourceLong(r,"refresh-epoch"),1).toString());r.put("needs-pull","1")
            t.bump()
        }
        val result=call(PhaseDRoute.SANITIZE,ExactJson.obj("resource" to ExactJson.text(review.resource.path),"key" to ExactJson.text(review.marker.key),"base_revision" to jlong(review.marker.revision),"confirmed" to jbool(true)))
        parseSanitizeAcknowledgement(result,review.marker.revision)
        state.tx{t->
            val saved=t.value("review/${review.nonce}")!!.objectFields();need(saved.string("state")=="sending")
            t.put("review/${review.nonce}",JsonValue.Obj(saved+mapOf("state" to ExactJson.text("acked"),"ack" to result)))
            val r=t.raw.at(state.partition,review.resource);r.put("refresh-epoch",Math.addExact(resourceLong(r,"refresh-epoch"),1).toString());r.put("needs-pull","1");t.bump()
        }
    }
    /** The receiver must finish delivery synchronously without reacquiring credentials/local owners. */
    fun export(drafts:CompositeAccountDraftEvidence,deliver:(ByteArray)->Unit) {
        need(drafts.partition==state.partition)
        val value=call(PhaseDRoute.EXPORT)
        validateExport(value);val encoded=bytes(value)
        drafts.withLease{read->
            need(drafts.partition==state.partition);val local=ExactJson.parse(bytes(read()),1_000_000,4096);need(!PortableMetadata.sensitive(local))
            state.tx({need(drafts.partition==state.partition&&!PortableMetadata.sensitive(read())&&StructuralJson.equal(local,read()))},{deliver(encoded.clone())}) {t->
                for(r in Resource.entries) {
                    val records=t.raw.at(state.partition,r)
                    for(name in records.names(""))if(name.startsWith("wire/")||name.startsWith("remote/")||name.contains("/wire/")||name.contains("/remote/")||name.contains("/pending/")||name.contains("/archive/")||name.startsWith("phase-d/privacy/review/")||name.startsWith("phase-d/history-catalogue/record/")) {
                        val retained=ExactJson.parse(records.get(name)!!,3_100_000,4096)
                        need(!PortableMetadata.sensitive(retained))
                        if(name.startsWith("wire/"))retainedWire(records,r,name)
                        if(name.startsWith("remote/"))retainedRemote(records,r,name)
                    }
                }
            }
        }
    }
    companion object {
        fun validateExport(v:JsonValue) {
            need(!PortableMetadata.sensitive(v)&&bytes(v).size<=20971520)
            val f=v.objectFields();keys(f,"format","format_version","exported_at","favourites","profiles","library","songs","media_mappings","listening_history")
            need(f.string("format")=="groovedl-personal-export"&&f.required("format_version")==jlong(2));f.string("exported_at")
            for(r in Resource.entries)for(row in array(f.required(r.path))){val record=RemoteRecord.parse(r,row);need(!record.deleted)}
            for(row in array(f.required("media_mappings")))need(MediaMapping.parse(row).target!=null)
            for(row in array(f.required("listening_history"))){val o=row.objectFields();keys(o,"revision","event");ExactJson.int64(o.required("revision"),true);ListeningEvent.parse(o.required("event"))}
        }
    }
}

internal fun parseSanitizeAcknowledgement(value:JsonValue,base:Long):Long {val f=value.objectFields();keys(f,"status","revision");val revision=ExactJson.int64(f.required("revision"),true);need(f.string("status")=="applied"&&revision>base);return revision}
