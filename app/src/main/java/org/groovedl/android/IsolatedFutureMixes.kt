package org.groovedl.android

import org.groovedl.server.*
import java.security.MessageDigest

/** Separate future-only cache. Not connected to the app's DailyMixRepository, queue or playback. */
class IsolatedFutureMixes(private val partition:PartitionKey) {
    private var fingerprint:String?=null
    private var cached:List<DailyMix> = emptyList()
    @Synchronized fun get(selection:RemoteRecord?,profile:RemoteRecord?,events:List<ListeningEvent>,
        catalogue:Map<MediaRef,Recording>,rowIdentities:Map<String,MediaRef>,localInputVersion:String,
        generate:(List<HydratedHistory>)->List<DailyMix>):List<DailyMix> {
        val projection=HistoryTaste.project(events,catalogue)
        val input=JsonValue.Arr(listOf(JsonValue.Str(partition.origin.value),JsonValue.Str(partition.deployment),JsonValue.Str(partition.account),JsonValue.Str(partition.generation),JsonValue.Str(TasteEvaluation.cacheKey(selection,profile)),JsonValue.Str(localInputVersion),
            JsonValue.Arr(events.sortedBy{it.id}.map{it.json()}),JsonValue.Arr(catalogue.entries.sortedBy{it.key.id}.map{(ref,r)->ExactJson.obj("ref" to ref.json(),"title" to JsonValue.Str(r.title),"names" to JsonValue.Arr(r.artists.map{JsonValue.Str(it)}),"album" to JsonValue.Str(r.album),"duration" to (r.duration?.let{JsonValue.Num(it.toString())}?:JsonValue.Null),"version" to JsonValue.Str(r.version),"explicit" to (r.explicit?.let{JsonValue.Bool(it)}?:JsonValue.Null),"artists" to JsonValue.Arr(r.artistRefs.map{it.json()}),"genres" to JsonValue.Arr(r.genres.map{JsonValue.Str(it)}))}),
            JsonValue.Arr(rowIdentities.entries.sortedBy{it.key}.map{ExactJson.obj("key" to JsonValue.Str(it.key),"ref" to it.value.json())})))
        val key=MessageDigest.getInstance("SHA-256").digest(ExactJson.encode(input).toByteArray()).joinToString(""){"%02x".format(it)}
        if(key!=fingerprint) {
            cached=generate(projection).map {mix->
                val ranked=mix.tracks.mapIndexedNotNull {index,row->
                    val recording=rowIdentities[row.key]?.let{catalogue[it]}
                    val influence=TasteEvaluation.selected(selection,profile,recording?.artistRefs.orEmpty(),recording?.genres.orEmpty())
                    if(influence.excluded)null else Triple(row,influence.ordinal,index)
                }.sortedWith(compareByDescending<Triple<Row,Int,Int>>{it.second}.thenBy{it.third}).map{it.first}
                mix.copy(tracks=ranked)
            };fingerprint=key
        }
        return cached.map{it.copy(tracks=it.tracks.toList())}
    }
}
