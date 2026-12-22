package org.groovedl.server

import java.math.BigInteger

class ResourceStopped : Exception("Resource operation stopped; retained state needs review.")
class ResourceReset : Exception("Resource identity changed; retained partition is frozen.")
class LiveSynchronizationDisabled : Exception("Live synchronization is disabled.")
internal fun need(ok:Boolean) { if(!ok)throw ProtocolFailure() }
internal fun jlong(n:Long)=JsonValue.Num(n.toString())
internal fun jbool(b:Boolean)=JsonValue.Bool(b)
internal fun keys(o:Map<String,JsonValue>,vararg names:String)=need(o.keys==names.toSet())
internal fun bytes(v:JsonValue):ByteArray = try {
    val buffer=Charsets.UTF_8.newEncoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .encode(java.nio.CharBuffer.wrap(ExactJson.encode(v)))
    ByteArray(buffer.remaining()).also{buffer.get(it)}
}catch(_:java.nio.charset.CharacterCodingException){throw ProtocolFailure()}
/** serde_json arbitrary_precision normalizes exponent E to e and inserts a missing '+' sign.
 * Count that compact representation for metadata limits, but keep RAW request bytes unchanged. */
internal fun compactMetadataBytes(v:JsonValue):Long {
    fun extras(x:JsonValue):Long=when(x) {
        is JsonValue.Num->{val i=x.raw.indexOfFirst{it=='e'||it=='E'};if(i>=0&&x.raw[i+1] in '0'..'9')1L else 0L}
        is JsonValue.Obj->x.fields.values.sumOf{extras(it)}
        is JsonValue.Arr->x.items.sumOf{extras(it)}
        else->0L
    }
    return bytes(v).size.toLong()+extras(v)
}
internal fun array(v:JsonValue)=(v as? JsonValue.Arr)?.items?:throw ProtocolFailure()
internal fun key(s:String):String {need(Regex("[A-Za-z0-9:._-]{1,256}").matches(s));return s}
internal fun textLimit(v:JsonValue,n:Int,blank:Boolean=false):String {
    val s=v.string();need(s.toByteArray(Charsets.UTF_8).size<=n && (blank || s.any{!rustWhitespace(it)}));return s
}
/** Canonical decimal comparison never expands exponents or routes numbers through floating point. */
object StructuralJson {
    private fun decimal(s:String):Triple<Boolean,String,BigInteger> {
        val negative=s.startsWith('-');val raw=s.removePrefix("-").lowercase().split('e');val m=raw[0].split('.')
        val digits=(m[0]+m.getOrElse(1){""}).trimStart('0')
        if(digits.isEmpty())return Triple(false,"0",BigInteger.ZERO)
        val significant=digits.trimEnd('0')
        return Triple(negative,significant,BigInteger(raw.getOrElse(1){"0"})+BigInteger.valueOf((digits.length-significant.length-m.getOrElse(1){""}.length).toLong()))
    }
    fun equal(a:JsonValue?,b:JsonValue?):Boolean=when {
        a is JsonValue.Num && b is JsonValue.Num -> decimal(a.raw)==decimal(b.raw)
        a is JsonValue.Obj && b is JsonValue.Obj -> a.fields.keys==b.fields.keys && a.fields.all{equal(it.value,b.fields[it.key])}
        a is JsonValue.Arr && b is JsonValue.Arr -> a.items.size==b.items.size && a.items.indices.all{equal(a.items[it],b.items[it])}
        else -> a==b
    }
}
object PortableMetadata {
    private val reserved:Set<String> by lazy {
        val raw=PortableMetadata::class.java.getResourceAsStream("/portable-reserved-keys.json")?.use{it.readBytes()}?:throw ProtocolFailure()
        array(ExactJson.parse(raw)).map{it.string()}.toSet()
    }
    fun sensitive(v:JsonValue):Boolean=when(v) {
        is JsonValue.Obj -> v.fields.any{(k,x)->k.filter{it in 'a'..'z'||it in 'A'..'Z'||it in '0'..'9'}.lowercase() in reserved || sensitive(x)}
        is JsonValue.Arr -> v.items.any(::sensitive)
        else -> false
    }
    private fun version(o:Map<String,JsonValue>)=o["schema_version"] is JsonValue.Num && (o["schema_version"] as JsonValue.Num).raw=="1"
    private fun ruleId(field:String,v:JsonValue):String?=try {
        val o=v.objectFields()
        if(field=="artist_rules") {
            val a=o.required("artist").objectFields();val id=a.string("id")
            if(a.string("provider")=="tido" && a.string("kind")=="artist" && Regex("[A-Za-z0-9._:-]{1,240}").matches(id))id else null
        }else textLimit(o.required("genre"),Int.MAX_VALUE).trim(::rustWhitespace).map{if(it in 'A'..'Z')it.lowercaseChar()else it}.joinToString("")
    }catch(_:ProtocolFailure){null}
    internal fun supportedRule(field:String,v:JsonValue):Boolean=try {
        val o=v.objectFields();val artist=field=="artist_rules"
        need(o.keys.all{it in if(artist)setOf("artist","display_name","action","weight")else setOf("genre","action","weight")})
        need(ruleId(field,v)!=null)
        if(artist){keys(o.required("artist").objectFields(),"provider","kind","id");textLimit(o.required("display_name"),512)}else textLimit(o.required("genre"),128)
        when(o.string("action")){"include"->need(ExactJson.int64(o.required("weight")) in 1..5);"exclude"->need("weight" !in o);else->throw ProtocolFailure()};true
    }catch(_:ProtocolFailure){false}
    private fun rules(field:String,v:JsonValue,old:JsonValue?=null) {
        val a=array(v);need(a.size<=100);val ids=a.mapNotNull{ruleId(field,it)};need(ids.size==ids.toSet().size)
        if(old==null)need(a.all{supportedRule(field,it)})
        else {val opaque=array(old).filter{!supportedRule(field,it)};val next=a.filter{!supportedRule(field,it)};need(opaque.size==next.size&&opaque.indices.all{StructuralJson.equal(opaque[it],next[it])})}
    }
    private fun field(name:String,v:JsonValue,profile:Boolean) {
        if(profile)when(name){
            "name"->textLimit(v,256);"notes"->textLimit(v,4000,true)
            "artist_rules","genre_rules"->rules(name,v)
            "legacy_artist_labels","legacy_genre_labels"->{val a=array(v);need(a.size<=100);a.forEach{textLimit(it,if(name=="legacy_artist_labels")512 else 128)}}
            else->throw ProtocolFailure()
        }else when(name){
            "provider_preference"->need(v.string() in setOf("automatic","tido"))
            "quality_intent"->need(v.string() in setOf("automatic","data_saver","standard","lossless_preferred","hires_preferred","immersive_preferred"))
            else->throw ProtocolFailure()
        }
    }
    fun author(v:JsonValue,profile:Boolean,base:JsonValue?=null) {
        val o=v.objectFields();need(version(o)&&!sensitive(v))
        if(profile)need(o.keys.containsAll(setOf("name","artist_rules","genre_rules")))
        if(base==null){o.forEach{(k,x)->if(k!="schema_version")field(k,x,profile)};return}
        val previous=base.objectFields();need(version(previous)&&!sensitive(base))
        for(k in previous.keys+o.keys){
            val old=previous[k];val next=o[k];if(StructuralJson.equal(old,next))continue
            need(k!="schema_version")
            if(profile && k in setOf("artist_rules","genre_rules")){need(old!=null&&next!=null);rules(k,next!!,old)}
            else if(next!=null)field(k,next,profile)
            else need(if(profile)k in setOf("notes","legacy_artist_labels","legacy_genre_labels")else k in setOf("provider_preference","quality_intent"))
        }
    }
}

enum class Resource(val path:String,val budget:ResourceBudget) {
    FAVOURITES("favourites",ResourceBudget(100,200,8192,1048576,listOf("track","artist","album"))),
    LIBRARY("library",ResourceBudget(10,2,8388608,10485760,listOf("playlist","preferences"),10000)),
    SONGS("songs",ResourceBudget(100,200,16384,2097152,listOf("track"),identity="youtube_only")),
    PROFILES("profiles",ResourceBudget(25,50,32768,1048576,listOf("profile","selection")));
    fun capabilities(c:Capabilities) {
        need(c.resources.keys==Resource.entries.map{it.path}.toSet())
        need(c.version=="0.4.5-draft" && c.serverVersion=="0.8.9-alpha.6" && c.resources[path]==budget && c.responseLimit==20971520L)
        need(listOf("revision_journals","tombstones","quarantine_projection","taste_preferences_v1","structured_errors").all{c.features[it]==true})
    }
    internal fun identity(k:String,kind:String) {
        key(k);need(kind in budget.kinds)
        when(this){
            SONGS->need(Regex("youtube:[A-Za-z0-9_-]{11}").matches(k))
            LIBRARY->need((k=="settings")== (kind=="preferences"))
            PROFILES->need((k=="active")== (kind=="selection"))
            else->Unit
        }
    }
    internal fun metadata(k:String,kind:String,v:JsonValue,deleted:Boolean,read:Boolean,base:JsonValue?=null) {
        val o=v.objectFields();need(compactMetadataBytes(v)<=budget.metadataBytes && !PortableMetadata.sensitive(v))
        if(deleted){need(kind !in setOf("selection","preferences") && o.isEmpty());return}
        when(kind){
            "track","artist","album"->{textLimit(o.required("title"),if(this==SONGS)2048 else 512);if(this==SONGS)need(o.string("youtube_id")==k.removePrefix("youtube:"))}
            "playlist"->{textLimit(o.required("name"),256);val a=array(o.required("tracks"));need(a.size<=10000);val ids=a.map{val t=it.objectFields();textLimit(t.required("title"),512);textLimit(t.required("id"),256,true).also{need(it.isNotEmpty())}};need(ids.size==ids.toSet().size)}
            "selection"->{val p=o.required("profile_key");if(p!==JsonValue.Null){key(p.string());need(p.string()!="active")}}
            "profile"->{if(read){if("schema_version" !in o)textLimit(o.required("name"),256)}else PortableMetadata.author(v,true,base)}
            "preferences"->if(!read)PortableMetadata.author(v,false,base)
        }
    }
}
class RemoteRecord(val key:String,val kind:String,val revision:Long,val deleted:Boolean,val metadata:JsonValue,val quarantined:Boolean=false) {
    override fun toString()="[remote record]"
    fun json():JsonValue {val f=linkedMapOf("key" to ExactJson.text(key),"kind" to ExactJson.text(kind),"metadata" to metadata,"deleted" to jbool(deleted),"revision" to jlong(revision));if(quarantined)f["quarantined"]=jbool(true);return JsonValue.Obj(f)}
    companion object {
        fun parse(resource:Resource,v:JsonValue):RemoteRecord {
            val o=v.objectFields();val marker="quarantined" in o
            if(marker)keys(o,"key","kind","metadata","deleted","revision","quarantined")else keys(o,"key","kind","metadata","deleted","revision")
            val k=o.string("key");val kind=o.string("kind");resource.identity(k,kind)
            val rev=ExactJson.int64(o.required("revision"),true);val deleted=o.bool("deleted");val metadata=o.required("metadata")
            if(marker)need(o.bool("quarantined")&&!deleted&&metadata===JsonValue.Null)
            else resource.metadata(k,kind,metadata,deleted,true)
            return RemoteRecord(k,kind,rev,deleted,metadata,marker)
        }
    }
}
class WireMutation(val key:String,val kind:String,val baseRevision:Long,val deleted:Boolean,val metadata:JsonValue,val convertLegacy:Boolean=false) {
    override fun toString()="[wire mutation]"
    fun json():JsonValue {val f=ExactJson.obj("key" to ExactJson.text(key),"kind" to ExactJson.text(kind),"base_revision" to jlong(baseRevision),"deleted" to jbool(deleted),"metadata" to metadata);return if(convertLegacy)JsonValue.Obj(f.fields+("convert_legacy" to jbool(true)))else f}
    fun validate(r:Resource,base:RemoteRecord?) {
        r.identity(key,kind);need(baseRevision>=0 && baseRevision==(base?.revision?:0L))
        if(base!=null)need(!base.quarantined && base.key==key && base.kind==kind)
        if(deleted)need(base!=null)
        if(convertLegacy){
            need(base!=null&&!base.deleted&&!deleted&&kind in setOf("profile","preferences")&&r in setOf(Resource.PROFILES,Resource.LIBRARY))
            LegacyTasteConversion.validate(base!!.metadata,metadata,kind=="profile");r.metadata(key,kind,metadata,false,true)
        }else r.metadata(key,kind,metadata,deleted,false,base?.takeUnless{it.deleted}?.metadata)
    }
    companion object { fun parse(v:JsonValue):WireMutation {val o=v.objectFields();need(o.keys==setOf("key","kind","base_revision","deleted","metadata")+(if("convert_legacy" in o)setOf("convert_legacy")else emptySet()));val conversion=o["convert_legacy"]?.boolean()?:false;return WireMutation(o.string("key"),o.string("kind"),o.long("base_revision"),o.bool("deleted"),o.required("metadata"),conversion)} }
}
class JournalPage(val changes:List<RemoteRecord>,val cursor:Long,val more:Boolean) {
    companion object {
        fun parse(r:Resource,v:JsonValue,after:Long):JournalPage {
            val o=v.objectFields();keys(o,"changes","cursor","has_more");val a=array(o.required("changes"));need(a.size<=r.budget.page)
            val records=a.map{RemoteRecord.parse(r,it)};var prev=after
            for(record in records){need(record.revision>prev);prev=record.revision}
            val cursor=o.long("cursor");val more=o.bool("has_more");need(cursor==prev&&(!more||records.isNotEmpty()))
            // The journal may repeat a key at later revisions; it may never repeat a revision.
            return JournalPage(records,cursor,more)
        }
    }
}
class ResourceList(val items:List<RemoteRecord>,val count:Long,val cursor:Long,val more:Boolean,val selection:RemoteRecord?) {
    companion object {fun parse(r:Resource,v:JsonValue,after:Long):ResourceList {
        val o=v.objectFields();need(o.keys==if(r==Resource.PROFILES)setOf("items","count","cursor","has_more","selection")else setOf("items","count","cursor","has_more"))
        val a=array(o.required("items")).map{RemoteRecord.parse(r,it)};need(a.size<=r.budget.page&&a.none{it.deleted||it.kind=="selection"})
        var prev=after;for(item in a){need(item.revision>prev);prev=item.revision}
        val cursor=o.long("cursor");val more=o.bool("has_more");need(cursor==prev&&(!more||a.isNotEmpty()));val count=o.long("count")
        val selection=if(r==Resource.PROFILES&&o.required("selection")!==JsonValue.Null)RemoteRecord.parse(r,o.required("selection")).also{need(it.kind=="selection"&&!it.deleted)}else null
        return ResourceList(a,count,cursor,more,selection)
    }}
}
class MutationResult(val key:String,val status:String,val revision:Long?,val current:RemoteRecord?) {
    companion object {fun parse(r:Resource,v:JsonValue,sent:List<WireMutation>):List<MutationResult> {
        val o=v.objectFields();keys(o,"results");val a=array(o.required("results"));need(a.size==sent.size)
        return a.mapIndexed{i,x->val f=x.objectFields();val k=f.string("key");need(k==sent[i].key)
            when(val s=f.string("status")) {
                "applied","unchanged"->{
                    keys(f,"key","status","revision");val revision=ExactJson.int64(f.required("revision"),true)
                    need(if(s=="applied")revision>sent[i].baseRevision else revision>=sent[i].baseRevision)
                    MutationResult(k,s,revision,null)
                }
                "conflict"->{keys(f,"key","status","current");val c=f.required("current");val record=if(c===JsonValue.Null)null else RemoteRecord.parse(r,c).also{need(it.key==k)};MutationResult(k,s,null,record)}
                else->throw ProtocolFailure()
            }
        }
    }}
}
