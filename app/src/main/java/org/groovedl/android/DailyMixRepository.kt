package org.groovedl.android

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

class DailyMixRepository(context: Context, private val library: LibraryStore, private val api: TidoApi,
    private val today:()->String={LocalDate.now().toString()}, private val clock:()->Long=System::currentTimeMillis) {
    private val prefs=context.getSharedPreferences("daily_mixes",Context.MODE_PRIVATE)
    private val generationLock=Any()
    private data class Snapshot(val day:String,val at:Long,val complete:Boolean,val hadAccount:Boolean,val mixes:List<DailyMix>,val taste:String="") {
        fun json()=JSONObject().put("day",day).put("at",at).put("complete",complete).put("hadAccount",hadAccount).put("taste",taste)
            .put("mixes",JSONArray().apply { mixes.forEach { put(it.json()) } })
    }
    @Volatile private var snapshots:List<Snapshot> = try {
        JSONArray(prefs.getString("snapshots","[]")).objects().take(3).map {
            Snapshot(it.getString("day"),it.getLong("at"),it.optBoolean("complete"),it.optBoolean("hadAccount"),
                it.getJSONArray("mixes").objects().take(3).map(DailyMix::parse),it.optString("taste"))
        }
    } catch(_:Exception){emptyList()}
    @Volatile var lastRefreshIncomplete=false; private set
    val currentDay get() = snapshots.firstOrNull()?.day.orEmpty()
    val incomplete get() = snapshots.firstOrNull()?.complete==false
    fun cached():List<DailyMix> = snapshots.firstOrNull()?.mixes.orEmpty()
    fun find(mediaId:String):DailyMix? = snapshots.asSequence().flatMap { it.mixes.asSequence() }.firstOrNull { it.row.key==mediaId }
    fun warmCatalogue() { snapshots.asReversed().forEach { snapshot -> snapshot.mixes.forEach { mix -> mix.tracks.forEach { api.rows[it.key]=it } } } }

    /** No generation lock is taken by cached()/find(): rendering never waits for network. */
    fun getOrGenerate(force:Boolean=false):List<DailyMix> = synchronized(generationLock) {
        val day=today();val now=clock()
        val accountVersion=api.store.generation.get()
        val hadAccount=try { api.store.get()!=null } catch(_:UserError){false}
        val favourites=library.list("favorites")
        val savedArtists=library.list("artists")
        val taste=DailyMixEngine.tasteKey(favourites,savedArtists)
        val variation=if(force)now.toString()else ""
        val artistSeeds=DailyMixEngine.artistSeeds(savedArtists,day,variation)
        val saved=snapshots.firstOrNull()
        if(!force&&saved!=null&&saved.taste==taste&&prefs.getString("attemptDay","")==day&&prefs.getBoolean("attemptAccount",false)==hadAccount&&
            now<prefs.getLong("retryAfter",0))return@synchronized saved.mixes
        if(!force&&saved!=null&&saved.taste==taste&&saved.day==day&&
            (saved.complete || (saved.hadAccount==hadAccount && now-saved.at in 0 until 15*60*1000L)))return@synchronized saved.mixes
        val recent=library.mixRecent(now)
        val history=library.history()
        val preferences=DailyMixEngine.preferences(favourites,recent,history,now,artistSeeds)
        val artists=DailyMixEngine.catalogueArtists(preferences,artistSeeds)
        val discoveries=cached().flatMap { it.tracks }.filter { track -> artistSeeds.any { DailyMixEngine.artistMatches(track.artist,it.title) } }.toMutableList();var complete=true
        if(hadAccount) for(artist in artists) {
            if(api.store.generation.get()!=accountVersion)throw UserError("The account changed. Refresh your mixes again.")
            try { discoveries+=api.search(artist.name).filter { DailyMixEngine.artistMatches(it.artist,artist.name) }.take(30) }
            catch(_:UserError) { complete=false }
        } else if(artists.isNotEmpty())complete=false
        if(api.store.generation.get()!=accountVersion)throw UserError("The account changed. Refresh your mixes again.")
        if(DailyMixEngine.tasteKey(library.list("favorites"),library.list("artists"))!=taste)throw UserError("Favourites changed while building mixes. Refresh again.")
        val mixes=DailyMixEngine.build(day,now,favourites,recent,history,discoveries,variation,artistSeeds)
        lastRefreshIncomplete=!complete
        prefs.edit().putString("attemptDay",day).putBoolean("attemptAccount",hadAccount)
            .putLong("retryAfter",if(complete)0 else now+15*60*1000L).apply()
        // A failed catalogue request must not replace a fuller, already cached daily set.
        if(!complete&&saved!=null&&saved.taste==taste&&saved.mixes.sumOf { it.tracks.size }>mixes.sumOf { it.tracks.size })return@synchronized saved.mixes
        val snapshot=Snapshot(day,now,complete,hadAccount,mixes,taste)
        snapshots=(listOf(snapshot)+snapshots.filter { old -> old.mixes.map { it.id }!=mixes.map { it.id } }).take(3)
        prefs.edit().putString("snapshots",JSONArray().apply { snapshots.forEach { put(it.json()) } }.toString()).apply()
        warmCatalogue()
        mixes
    }
}
