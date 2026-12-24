package org.groovedl.android

import org.groovedl.server.*

class FavouriteReviewBudget : Exception("Review safety budget exceeded; all original data retained.")

/** An explicit app metadata extension, never an inference from an opaque Row.id. */
object FavouriteProjection {
    const val IDENTITY="groovedl_media_v1"
    fun catalogue(row:Row):Row = if(row.kind !in setOf("track","artist","album"))row else try {
        val ref=MediaRef("tido",row.kind,row.id)
        row.copy(opaque=jsonEncode((if(row.opaque.isBlank())emptyMap()else jsonObject(row.opaque))+(IDENTITY to ref.json())))
    }catch(_:Exception){row}
    fun identity(row:Row):MediaRef {
        val ref=MediaRef.parse(jsonObject(row.opaque)[IDENTITY]?:throw UserError("Provider identity needs review."))
        if(ref.provider!="tido"||ref.kind!=row.kind||ref.id!=row.id)throw UserError("Provider identity needs review.")
        return ref
    }
    fun key(row:Row):String=identity(row).let{"${it.provider}:${it.kind}:${it.id}"}
    fun metadata(row:Row):JsonValue {
        val ref=identity(row)
        val value=ExactJson.obj("title" to jsonText(row.title),"groovedl_mobile" to ExactJson.obj(
            "version" to JsonValue.Num("1"),"media" to ref.json(),"artist" to jsonText(row.artist),"album" to jsonText(row.album)))
        if(PortableMetadata.sensitive(ExactJson.parse(row.storageJson()))||row.title.isBlank()||row.title.toByteArray().size>512||ExactJson.encode(value).toByteArray().size>8192)throw UserError("Favourite metadata is blocked; original retained.")
        return value
    }
    fun row(record:RemoteRecord):Row {
        if(record.deleted||record.quarantined)throw UserError("Retained server entry needs review.")
        val f=(record.metadata as? JsonValue.Obj)?.fields?:throw UserError("Unsupported favourite.")
        if(f.keys!=setOf("title","groovedl_mobile"))throw UserError("Unrecognized favourite format; retained.")
        val m=(f["groovedl_mobile"] as? JsonValue.Obj)?.fields?:throw UserError("Unsupported favourite.")
        if(m.keys!=setOf("version","media","artist","album")||m["version"]!=JsonValue.Num("1"))throw UserError("Unsupported favourite version.")
        val ref=MediaRef.parse(m.getValue("media"));if(ref.provider!="tido"||ref.kind!=record.kind||record.key!="tido:${ref.kind}:${ref.id}")throw UserError("Unverified favourite identity.")
        val row=Row(ref.kind,ref.id,f.text("title"),m.text("artist"),m.text("album"),opaque=jsonEncode(mapOf(IDENTITY to ref.json())))
        metadata(row);return row
    }
    data class Change(val key:String,val local:Row?,val remote:RemoteRecord?,val upload:Boolean,val deleted:Boolean)
    data class Plan(val changes:List<Change>,val blocked:List<String>,val retained:Int) {
        val uploads get()=changes.count{it.upload}
        val downloads get()=changes.count{!it.upload}
        val removals get()=changes.count{it.deleted}
    }
    /** Absence alone never removes anything. A deletion needs an explicit owned edit or tombstone. */
    fun plan(local:List<Row>,remote:List<RemoteRecord>,baseline:Map<String,RemoteRecord>):Plan {
        val blocked=mutableListOf<String>();val mapped=linkedMapOf<String,Row>();val changes=mutableListOf<Change>()
        for(row in local)try{val k=key(row);metadata(row);if(mapped.putIfAbsent(k,row)!=null)blocked+="Duplicate identity retained"}catch(_:Exception){blocked+="Local identity or metadata requires review"}
        val duplicateKeys=local.mapNotNull{runCatching{key(it)}.getOrNull()}.groupingBy{it}.eachCount().filterValues{it>1}.keys
        val remotes=remote.associateBy{it.key}
        for(k in mapped.keys+remotes.keys+baseline.keys) {
            if(k in duplicateKeys)continue
            val l=mapped[k];val r=remotes[k];val b=baseline[k]
            if(r?.quarantined==true){blocked+="Quarantined server entry retained";continue}
            try{if(r!=null&&!r.deleted)row(r)}catch(_:Exception){blocked+="Server format or identity requires review";continue}
            val lm=l?.let(::metadata);val bm=b?.takeUnless{it.deleted||it.quarantined}?.metadata
            val rm=r?.takeUnless{it.deleted}?.metadata
            val localChanged=!StructuralJson.equal(lm,bm);val remoteChanged=!StructuralJson.equal(r?.json(),b?.json())
            when {
                StructuralJson.equal(lm,rm)->Unit
                b==null&&l!=null&&r==null->changes+=Change(k,l,null,true,false)
                b==null&&l==null&&r!=null&&!r.deleted->changes+=Change(k,null,r,false,false)
                localChanged&&remoteChanged->{blocked+="Concurrent change or tombstone needs reconciliation"}
                localChanged&&r!=null->{changes+=Change(k,l,r,true,l==null)}
                !localChanged&&r!=null->{changes+=Change(k,l,r,false,r.deleted)}
                else->blocked+="Unexplained absence retained"
            }
        }
        return Plan(changes,blocked,local.size)
    }
}
