package org.groovedl.server

/** Local-only typed enrichment, never uploaded/exported as event data. Eviction is not deletion. */
class HistoryCatalogueCache(access:ResourceAccess,storage:ResourceStorage) {
    private val s=PhaseDStorage(access,storage,"history-catalogue")
    private fun key(ref:MediaRef)=ref.requireTarget().id
    fun put(record:Recording,providerEpoch:String,owner:ReviewedSource)=owner.withLease{valid->s.tx({need(valid())}){t->
        need(valid());textLimit(ExactJson.text(providerEpoch),160)
        val value=ExactJson.obj("ref" to record.ref.json(),"title" to ExactJson.text(record.title),"artists" to JsonValue.Arr(record.artists.map(ExactJson::text)),"album" to ExactJson.text(record.album),"duration" to (record.duration?.let(::jlong)?:JsonValue.Null),"version" to ExactJson.text(record.version),"explicit" to (record.explicit?.let(::jbool)?:JsonValue.Null),"artist_refs" to JsonValue.Arr(record.artistRefs.map{it.json()}),"genres" to JsonValue.Arr(record.genres.map(ExactJson::text)),"provider_epoch" to ExactJson.text(providerEpoch))
        t.put("record/${key(record.ref)}",value);t.bump()
    }}
    fun read(providerEpoch:String):Map<MediaRef,Recording> = s.tx{t->
        t.names("record/").mapNotNull{name->val f=t.value(name)!!.objectFields()
            keys(f,"ref","title","artists","album","duration","version","explicit","artist_refs","genres","provider_epoch")
            val ref=MediaRef.parse(f.required("ref"));need(name=="record/${key(ref)}")
            if(f.string("provider_epoch")!=providerEpoch)null else ref to Recording(ref,f.string("title"),array(f.required("artists")).map{it.string()},f.string("album"),f.required("duration").let{if(it===JsonValue.Null)null else ExactJson.int64(it,true)},f.string("version"),f.required("explicit").let{if(it===JsonValue.Null)null else it.boolean()},array(f.required("artist_refs")).map(MediaRef::parse),array(f.required("genres")).map{it.string()})
        }.toMap()
    }
    fun evict(ref:MediaRef)=s.tx{t->t.raw.remove("phase-d/history-catalogue/record/${key(ref)}");t.bump()}
}
