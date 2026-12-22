package org.groovedl.server

/** Opaque, immutable tuple. No inference from Row.key, spelling, ID length or display metadata. */
data class MediaRef(val provider:String,val kind:String,val id:String) {
    init {
        need(when(provider){
            "youtube"->kind=="track"&&Regex("[A-Za-z0-9_-]{11}").matches(id)
            "tido"->kind in setOf("track","artist","album")&&Regex("[A-Za-z0-9._:-]{1,240}").matches(id)
            else->false
        })
    }
    fun json()=ExactJson.obj("provider" to ExactJson.text(provider),"kind" to ExactJson.text(kind),"id" to ExactJson.text(id))
    fun requireSource()=also{need(provider=="youtube"&&kind=="track")}
    fun requireTarget()=also{need(provider=="tido"&&kind=="track")}
    override fun toString()="[media reference]"
    companion object {fun parse(v:JsonValue):MediaRef {val f=v.objectFields();keys(f,"provider","kind","id");return MediaRef(f.string("provider"),f.string("kind"),f.string("id"))}}
}
class MediaMapping(val source:MediaRef,val target:MediaRef?,val revision:Long) {
    init {source.requireSource();target?.requireTarget();need(revision>0)}
    fun json()=ExactJson.obj("source" to source.json(),"target" to (target?.json()?:JsonValue.Null),"state" to ExactJson.text(if(target==null)"unmapped"else"user_confirmed"),"revision" to jlong(revision))
    override fun toString()="[mapping]"
    companion object {fun parse(v:JsonValue):MediaMapping {
        val f=v.objectFields();keys(f,"source","target","state","revision")
        val target=f.required("target").let{if(it===JsonValue.Null)null else MediaRef.parse(it)}
        need(f.string("state")==if(target==null)"unmapped"else"user_confirmed")
        return MediaMapping(MediaRef.parse(f.required("source")),target,ExactJson.int64(f.required("revision"),true))
    }}
}
class MappingIntent(val source:MediaRef,val target:MediaRef?,val baseRevision:Long) {
    init {source.requireSource();target?.requireTarget();need(baseRevision>=0)}
    fun json()=ExactJson.obj("source" to source.json(),"target" to (target?.json()?:JsonValue.Null),"base_revision" to jlong(baseRevision))
    companion object {fun parse(v:JsonValue):MappingIntent {
        val f=v.objectFields();keys(f,"source","target","base_revision")
        return MappingIntent(MediaRef.parse(f.required("source")),f.required("target").let{if(it===JsonValue.Null)null else MediaRef.parse(it)},f.long("base_revision"))
    }}
}
internal data class MappingOutcome(val status:String,val record:MediaMapping?) {
    companion object {fun parse(v:JsonValue,sent:MappingIntent):MappingOutcome {
        val f=v.objectFields();val status=f.string("status")
        val row=when(status){
            "conflict"->{keys(f,"status","current");f.required("current").let{if(it===JsonValue.Null)null else MediaMapping.parse(it)}}
            "applied","unchanged"->{keys(f,"status","mapping");MediaMapping.parse(f.required("mapping")).also{
                need(it.target==sent.target);need(if(status=="applied")it.revision>sent.baseRevision else it.revision>=sent.baseRevision)
            }}
            else->throw ProtocolFailure()
        }
        need(row==null||row.source==sent.source);return MappingOutcome(status,row)
    }}
}
internal fun <T> decodedPage(v:JsonValue,after:Long,decode:(JsonValue)->T,revision:(T)->Long):Triple<List<T>,Long,Boolean> {
    val f=v.objectFields();keys(f,"changes","cursor","has_more")
    val rows=array(f.required("changes")).map(decode);need(rows.size<=200)
    var previous=after;for(row in rows){need(revision(row)>previous);previous=revision(row)}
    need(f.long("cursor")==previous&&(!f.bool("has_more")||rows.isNotEmpty()))
    return Triple(rows,previous,f.bool("has_more"))
}
