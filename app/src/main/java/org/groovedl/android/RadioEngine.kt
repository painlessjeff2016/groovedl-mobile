package org.groovedl.android

import org.json.JSONObject
import kotlin.random.Random

data class RadioSeed(val kind:String,val artist:String,val title:String="") {
    val label get()=if(kind=="artist")"$artist Radio"else"$title Radio"
    fun json()=JSONObject().put("kind",kind).put("artist",artist).put("title",title)
    companion object {
        fun artist(row:Row)=RadioSeed("artist",if(row.kind=="artist")row.title else row.artist)
        fun song(row:Row)=RadioSeed("song",row.artist,row.title)
        fun parse(j:JSONObject):RadioSeed {
            val kind=j.getString("kind");val artist=j.getString("artist").trim();val title=j.optString("title").trim()
            if(kind !in setOf("artist","song")||artist.isEmpty()||artist.length>300||title.length>400||(kind=="song"&&title.isEmpty()))throw UserError("Choose an artist or song for radio.")
            return RadioSeed(kind,artist,title)
        }
    }
}
object RadioEngine {
    /** Local co-listening links, rather than an external recommendation service. */
    fun artists(seed:RadioSeed,history:List<ListenEvent>,now:Long):List<String> {
        if(seed.kind=="artist")return listOf(seed.artist)
        val events=history.filter { it.heardMs>0&&it.at in now-90*86400000L..now }
        val anchors=events.filter { DailyMixEngine.artistMatches(it.track.artist,seed.artist) }
        val scores=linkedMapOf<String,Pair<String,Int>>()
        for(event in events) {
            if(event.track.artist.isBlank()||DailyMixEngine.artistMatches(event.track.artist,seed.artist))continue
            if(anchors.any { kotlin.math.abs(it.at-event.at)<=45*60*1000L }) {
                val key=DailyMixEngine.normalize(event.track.artist);val old=scores[key]
                scores[key]=event.track.artist to ((old?.second?:0)+1)
            }
        }
        return listOf(seed.artist)+scores.values.sortedByDescending { it.second }.take(2).map { it.first }
    }
    fun select(seed:RadioSeed,artists:List<String>,pool:List<Row>,exclude:List<Row>,count:Int=30,random:Random=Random.Default):List<Row> {
        val ids=exclude.map { it.key }.toSet();val recordings=exclude.map(DailyMixEngine::recordingKey).toSet()
        val valid=pool.filter { row -> row.kind=="track"&&row.id.isNotBlank()&&row.title.isNotBlank()&&row.key !in ids&&
            DailyMixEngine.recordingKey(row) !in recordings&&artists.any { DailyMixEngine.artistMatches(row.artist,it) } }
            .distinctBy { it.key }.distinctBy(DailyMixEngine::recordingKey)
        val primary=valid.filter { DailyMixEngine.artistMatches(it.artist,seed.artist) }.shuffled(random).toMutableList()
        val related=valid.filterNot { DailyMixEngine.artistMatches(it.artist,seed.artist) }.shuffled(random).toMutableList()
        val result=mutableListOf<Row>()
        while(result.size<count&&(primary.isNotEmpty()||related.isNotEmpty())) {
            val source=if(result.size%3==2&&related.isNotEmpty()||primary.isEmpty())related else primary
            result+=source.removeAt(0)
        }
        return result
    }
}
class RadioRepository(private val library:LibraryStore,private val api:TidoApi,private val mixes:DailyMixRepository) {
    fun generate(seed:RadioSeed,exclude:List<Row> = emptyList(),includeSeed:Row?=null):List<Row> {
        RadioSeed.parse(seed.json())
        val version=api.store.generation.get()
        val artists=RadioEngine.artists(seed,library.history(),System.currentTimeMillis())
        val pool=(library.list("favorites")+library.list("recent")+mixes.cached().flatMap { it.tracks }).toMutableList()
        var failed=false
        for(artist in artists) {
            if(api.store.generation.get()!=version)throw UserError("The account changed. Start the radio again.")
            try { pool+=api.search(artist) } catch(_:UserError){failed=true;break}
        }
        if(api.store.generation.get()!=version)throw UserError("The account changed. Start the radio again.")
        val initial=includeSeed?.takeIf { it.kind=="track" }?.let { listOf(it) }.orEmpty()
        val tracks=initial+RadioEngine.select(seed,artists,pool,exclude+initial,30-initial.size)
        if(tracks.isEmpty())throw UserError(if(failed)"Could not load radio. Check your connection and Eclipse account."else"No new tracks are available for this radio.")
        tracks.forEach { api.rows[it.key]=it }
        return tracks
    }
}
