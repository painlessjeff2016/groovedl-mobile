package org.groovedl.server

import java.security.MessageDigest

sealed class FieldEdit {
    class Set(val value:JsonValue):FieldEdit()
    object Remove:FieldEdit()
}
class TasteComparison(val merged:JsonValue?,val conflicts:Set<String>,val blocked:String?=null)
object TasteThreeWay {
    fun compare(base:JsonValue,local:JsonValue,remote:JsonValue?,fields:Set<String>):TasteComparison {
        if(remote==null||remote===JsonValue.Null)return TasteComparison(null,emptySet(),"remote_deleted")
        val b=base.objectFields();val l=local.objectFields();val r=remote.objectFields()
        if(listOf(b,l,r).any{it["schema_version"]!=jlong(1)})return TasteComparison(null,emptySet(),"unsupported_version")
        need(!PortableMetadata.sensitive(base)&&!PortableMetadata.sensitive(local)&&!PortableMetadata.sensitive(remote))
        val out=r.toMutableMap();val conflicts=mutableSetOf<String>()
        for(k in fields)when {
            StructuralJson.equal(r[k],b[k])->if(k in l)out[k]=l.getValue(k)else out.remove(k)
            StructuralJson.equal(r[k],l[k])->Unit
            else->conflicts+=k
        }
        return TasteComparison(if(conflicts.isEmpty())JsonValue.Obj(out)else null,conflicts)
    }
}
class TasteDraft private constructor(val base:RemoteRecord,val local:JsonValue,val fields:Set<String>) {
    companion object {
        fun edit(base:RemoteRecord,edits:Map<String,FieldEdit>):TasteDraft {
            need(base.kind in setOf("profile","preferences")&&!base.deleted&&!base.quarantined)
            val frozen=RemoteRecord.parse(if(base.kind=="profile")Resource.PROFILES else Resource.LIBRARY,ExactJson.parse(bytes(base.json())))
            val f=frozen.metadata.objectFields().toMutableMap()
            for((key,edit) in edits)when(edit){is FieldEdit.Set->f[key]=ExactJson.parse(bytes(edit.value));FieldEdit.Remove->f.remove(key)}
            val local=JsonValue.Obj(f);PortableMetadata.author(local,base.kind=="profile",frozen.metadata);need(compactMetadataBytes(local)<=if(base.kind=="profile")32768 else 8388608)
            return TasteDraft(frozen,local,edits.keys.toSet())
        }
    }
    /** Arrays/nested fields atomic. Original B/L remain immutable across every repeated conflict. */
    fun reconcile(remote:RemoteRecord):TasteMerge {
        need(remote.key==base.key&&remote.kind==base.kind&&!remote.deleted&&!remote.quarantined)
        val right=ExactJson.parse(bytes(remote.metadata));val r=right.objectFields()
        need(r["schema_version"]==JsonValue.Num("1")&&local.objectFields()["schema_version"]==JsonValue.Num("1"))
        val comparison=TasteThreeWay.compare(base.metadata,local,right,fields)
        need(comparison.blocked==null)
        val merged=comparison.merged?.also{PortableMetadata.author(it,base.kind=="profile",right)}
        val overlap=comparison.conflicts
        return TasteMerge(this,RemoteRecord.parse(if(base.kind=="profile")Resource.PROFILES else Resource.LIBRARY,ExactJson.parse(bytes(remote.json()))),merged,overlap)
    }
}
class TasteMerge internal constructor(val original:TasteDraft,val remote:RemoteRecord,val merged:JsonValue?,val conflicts:Set<String>) {
    override fun toString()="[taste reconciliation]"
}
object LegacyTasteConversion {
    fun build(old:JsonValue,profile:Boolean,confirmed:Boolean):JsonValue {
        need(confirmed&&!PortableMetadata.sensitive(old));val o=old.objectFields()
        val additions=if(profile)setOf("schema_version","artist_rules","genre_rules","legacy_artist_labels","legacy_genre_labels")else setOf("schema_version","provider_preference","quality_intent")
        need(o.keys.intersect(additions).isEmpty());val out=o.toMutableMap();out["schema_version"]=jlong(1)
        if(profile) {
            textLimit(o.required("name"),256);o["notes"]?.let{textLimit(it,4000,true)}
            out["artist_rules"]=JsonValue.Arr(emptyList());out["genre_rules"]=JsonValue.Arr(emptyList())
            for((source,target,max) in listOf(Triple("artists","legacy_artist_labels",512),Triple("genres","legacy_genre_labels",128)))o[source]?.let{value->
                // Unsupported legacy containers stay recoverable/read-only; never infer artist IDs.
                val a=array(value);need(a.size<=100);a.forEach{textLimit(it,max)};out[target]=value
            }
        }
        val result=ExactJson.parse(bytes(JsonValue.Obj(out)));need(compactMetadataBytes(result)<=if(profile)32768 else 8388608)
        return result
    }
    fun validate(old:JsonValue,next:JsonValue,profile:Boolean)=need(StructuralJson.equal(build(old,profile,true),next))
}
class TasteInfluence(val excluded:Boolean,val ordinal:Int,val supported:Boolean) {
    override fun toString()="[taste influence]"
}
object TasteEvaluation {
    private fun genre(s:String)=s.trim(::rustWhitespace).map{if(it in 'A'..'Z')it.lowercaseChar()else it}.joinToString("")
    fun evaluate(profile:JsonValue,artists:List<MediaRef>,genres:List<String>):TasteInfluence {
        val f=(profile as? JsonValue.Obj)?.fields?:return TasteInfluence(false,0,false)
        if(f["schema_version"]!=jlong(1))return TasteInfluence(false,0,false)
        var weight=0;var excluded=false
        for(field in listOf("artist_rules","genre_rules")) {
            val rows=(f[field] as? JsonValue.Arr)?.items?:continue
            for(row in rows) {
                if(!PortableMetadata.supportedRule(field,row))continue
                val rule=row.objectFields()
                val matches=if(field=="artist_rules")try{val id=MediaRef.parse(rule.required("artist"));id.provider=="tido"&&id.kind=="artist"&&id in artists}catch(_:ProtocolFailure){false}
                    else genres.any{genre(it)==genre(rule.string("genre"))}
                if(matches)if(rule.string("action")=="exclude")excluded=true else weight=maxOf(weight,rule.long("weight").toInt())
            }
        }
        return TasteInfluence(excluded,if(excluded)0 else weight,true)
    }
    fun selected(selection:RemoteRecord?,profile:RemoteRecord?,artists:List<MediaRef>,genres:List<String>):TasteInfluence {
        if(selection==null||selection.deleted||selection.quarantined)return TasteInfluence(false,0,false)
        val key=selection.metadata.objectFields().required("profile_key")
        if(key===JsonValue.Null||profile==null||profile.key!=key.string()||profile.deleted||profile.quarantined)return TasteInfluence(false,0,false)
        return evaluate(profile.metadata,artists,genres)
    }
    /** Preserve unrelated selection extensions, including when explicitly clearing selection. */
    fun selection(previous:JsonValue?,key:String?):JsonValue {
        val fields=previous?.let{need(!PortableMetadata.sensitive(it));it.objectFields()}?:emptyMap()
        key?.let{key(it);need(it!="active")}
        return JsonValue.Obj(fields+("profile_key" to (key?.let(ExactJson::text)?:JsonValue.Null)))
    }
    /** Consumer invalidates only its isolated future derived cache, never queue/current audio. */
    fun cacheKey(selection:RemoteRecord?,profile:RemoteRecord?):String = MessageDigest.getInstance("SHA-256")
        .digest(bytes(JsonValue.Arr(listOf(selection?.json()?:JsonValue.Null,profile?.json()?:JsonValue.Null))))
        .joinToString(""){"%02x".format(it)}
}
