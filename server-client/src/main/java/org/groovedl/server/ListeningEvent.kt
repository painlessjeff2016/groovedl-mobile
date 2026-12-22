package org.groovedl.server

/** Wire shape is immutable; v1 is read/replay only. No cached catalogue duration substitution. */
class ListeningEvent private constructor(val id:String,val installation:String,val track:MediaRef,val at:Long,val heard:Long,
    val duration:Long?,val version:Long,val provenance:String?) {
    fun json():JsonValue {
        val fields=linkedMapOf("event_id" to ExactJson.text(id),"installation_id" to ExactJson.text(installation),"track" to track.json(),
            "at_ms" to jlong(at),"heard_ms" to jlong(heard),"duration_ms" to (duration?.let(::jlong)?:JsonValue.Null),"qualification_version" to jlong(version))
        if(version==2L)fields["provenance"]=ExactJson.text(provenance!!)
        return JsonValue.Obj(fields)
    }
    fun sendableAt(now:Long):Boolean=at<=RetryAfter.add(now,86400000)
    override fun toString()="[listening event]"
    companion object {
        fun measured(id:String,installation:String,track:MediaRef,at:Long,heard:Long,duration:Long?)=
            parse(ExactJson.obj("event_id" to ExactJson.text(id),"installation_id" to ExactJson.text(installation),"track" to track.json(),"at_ms" to jlong(at),"heard_ms" to jlong(heard),"duration_ms" to (duration?.let(::jlong)?:JsonValue.Null),"qualification_version" to jlong(2),"provenance" to ExactJson.text("measured")))
        /** Only an explicit reviewed retained qualification may call this; never recents. */
        fun legacyQualified(id:String,installation:String,track:MediaRef,at:Long,heard:Long,confirmed:Boolean):ListeningEvent {
            need(confirmed)
            val f=measuredFields(id,installation,track,at,heard)+( "provenance" to ExactJson.text("legacy_qualified"))
            return parse(JsonValue.Obj(f))
        }
        private fun measuredFields(id:String,installation:String,track:MediaRef,at:Long,heard:Long)=mapOf("event_id" to ExactJson.text(id),"installation_id" to ExactJson.text(installation),"track" to track.json(),"at_ms" to jlong(at),"heard_ms" to jlong(heard),"duration_ms" to JsonValue.Null,"qualification_version" to jlong(2))
        fun parse(v:JsonValue):ListeningEvent {
            val f=v.objectFields();val version=f.long("qualification_version")
            val names=setOf("event_id","installation_id","track","at_ms","heard_ms","duration_ms","qualification_version")
            need(f.keys==if(version==1L)names else names+"provenance")
            val duration=f.required("duration_ms").let{if(it===JsonValue.Null)null else ExactJson.int64(it,true)}
            need(duration==null||duration<=86400000)
            val heard=ExactJson.int64(f.required("heard_ms"),true);need(heard<=86400000)
            val provenance=if(version==1L)null else f.string("provenance")
            val threshold=when {
                version==1L&&duration!=null->minOf(30000,(duration+1)/2)
                version==2L&&provenance=="measured"->if(duration==null)30000 else (duration/2).coerceIn(1000,30000)
                version==2L&&provenance=="legacy_qualified"&&duration==null->1000
                else->throw ProtocolFailure()
            }
            need(heard>=threshold)
            return ListeningEvent(uuid4(f.string("event_id")),uuid4(f.string("installation_id")),MediaRef.parse(f.required("track")).requireTarget(),ExactJson.int64(f.required("at_ms"),true),heard,duration,version,provenance)
        }
    }
}
class HistoryChange(val id:String,val revision:Long,val event:ListeningEvent?) {
    fun json()=ExactJson.obj("event_id" to ExactJson.text(id),"revision" to jlong(revision),"deleted" to jbool(event==null),"event" to (event?.json()?:JsonValue.Null))
    companion object {fun parse(v:JsonValue):HistoryChange {
        val f=v.objectFields();keys(f,"event_id","revision","deleted","event")
        val id=uuid4(f.string("event_id"));val event=f.required("event").let{if(it===JsonValue.Null)null else ListeningEvent.parse(it)}
        need(f.bool("deleted")== (event==null)&& (event==null||event.id==id))
        return HistoryChange(id,ExactJson.int64(f.required("revision"),true),event)
    }}
}
internal data class HistoryResult(val id:String,val status:String,val revision:Long) {
    companion object {fun parse(v:JsonValue,ids:List<String>,delete:Boolean):List<HistoryResult> {
        val f=v.objectFields();keys(f,"results");val rows=array(f.required("results"));need(rows.size==ids.size)
        return rows.mapIndexed{i,value->val r=value.objectFields();keys(r,"event_id","status","revision")
            val status=r.string("status");need(r.string("event_id")==ids[i]&&status in if(delete)setOf("deleted")else setOf("applied","unchanged","deleted","conflict"))
            HistoryResult(ids[i],status,ExactJson.int64(r.required("revision"),true))
        }
    }}
}
