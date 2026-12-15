package org.groovedl.android

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random

data class ListenEvent(val track: Row, val at: Long, val heardMs: Long) {
    fun json() = JSONObject().put("track",track.json()).put("at",at).put("heardMs",heardMs)
    companion object {
        fun parse(j: JSONObject) = ListenEvent(Row.saved(j.getJSONObject("track")),j.getLong("at"),j.getLong("heardMs"))
    }
}
data class ArtistPreference(val name: String, val weight: Double)
data class DailyMix(val id: String, val title: String, val artists: List<String>, val tracks: List<Row>) {
    val row get() = Row("mix",id,title,artists.take(3).joinToString(" · "),artwork=tracks.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty())
    fun json() = JSONObject().put("id",id).put("title",title).put("artists",JSONArray(artists))
        .put("tracks",JSONArray().apply { tracks.forEach { put(it.json()) } })
    companion object {
        fun parse(j: JSONObject) = DailyMix(j.getString("id"),j.getString("title"),
            j.getJSONArray("artists").let { a -> (0 until a.length()).map { a.getString(it) } },
            j.getJSONArray("tracks").objects().map { Row.saved(it) }.filter { it.kind=="track" }.take(30))
    }
}

/** Local taste ranking. The catalogue supplies deeper cuts, not a claimed similarity model. */
object DailyMixEngine {
    private const val DAY = 86_400_000L
    private fun usable(row: Row) = row.kind=="track" && row.id.isNotBlank() && row.title.isNotBlank()
    fun normalize(value: String) = Normalizer.normalize(value,Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"),"").lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+")," ").trim()
    fun artistMatches(credit: String, artist: String): Boolean {
        val wanted=normalize(artist)
        if(wanted.isEmpty())return false
        if(normalize(credit)==wanted)return true
        return credit.split(Regex("\\s+(?:feat\\.?|ft\\.?|featuring)\\s+|\\s*;\\s*|,\\s+|\\s+&\\s+",RegexOption.IGNORE_CASE))
            .any { normalize(it)==wanted }
    }
    fun recordingKey(row: Row) = normalize(row.artist)+":"+normalize(row.title)
    private fun weights(favourites: List<Row>, recent: List<Row>, history: List<ListenEvent>, now: Long): Map<String,Double> {
        val scores=linkedMapOf<String,Double>()
        favourites.filter(::usable).distinctBy { it.key }.forEach { scores[it.key]=8.0 }
        // Older app versions retained unique recent plays, but not qualified play counts.
        recent.filter(::usable).distinctBy { it.key }.take(100).forEachIndexed { i,row ->
            scores[row.key]=(scores[row.key]?:0.0)+1.5/(1+i*.1)
        }
        history.filter { usable(it.track) && it.heardMs>0 && it.at in (now-90*DAY)..now }.forEach {
            val age=(now-it.at).toDouble()/DAY
            scores[it.track.key]=(scores[it.track.key]?:0.0)+2.0*0.5.pow(age/14.0)
        }
        return scores.mapValues { (_,value)->value.coerceAtMost(24.0) }
    }
    private fun seeds(favourites: List<Row>, recent: List<Row>, history: List<ListenEvent>, now: Long): List<Row> =
        (favourites+history.filter { it.at in (now-90*DAY)..now && it.heardMs>0 }.sortedByDescending { it.at }.map { it.track }+recent)
            .filter(::usable).distinctBy { it.key }
    fun preferences(favourites: List<Row>, recent: List<Row>, history: List<ListenEvent>, now: Long, favouriteArtists:List<Row> = emptyList()): List<ArtistPreference> {
        val scores=weights(favourites,recent,history,now)
        val names=linkedMapOf<String,String>();val artists=linkedMapOf<String,Double>()
        seeds(favourites,recent,history,now).forEach { row ->
            val key=normalize(row.artist)
            if(key.isNotEmpty()) { names.putIfAbsent(key,row.artist);artists[key]=(artists[key]?:0.0)+(scores[row.key]?:1.0) }
        }
        val explicit=favouriteArtists.filter { it.kind=="artist"&&normalize(it.title).isNotBlank() }.distinctBy { normalize(it.title) }.take(6)
        explicit.forEach { row -> val key=normalize(row.title);names[key]=row.title;artists[key]=(artists[key]?:0.0)+12.0 }
        val ranked=artists.entries.sortedWith(compareByDescending<Map.Entry<String,Double>> { it.value }.thenBy { it.key })
        val reserved=explicit.map { normalize(it.title) }.toSet()
        val chosen=(ranked.filter { it.key in reserved }+ranked.filter { it.key !in reserved }).take(12).map { it.key }.toSet()
        return artists.entries.filter { it.key in chosen }.sortedWith(compareByDescending<Map.Entry<String,Double>> { it.value }.thenBy { it.key })
            .take(12).map { ArtistPreference(names.getValue(it.key),it.value) }
    }
    fun artistSeeds(rows:List<Row>,day:String,variation:String=""):List<Row> {
        val artists=rows.filter { it.kind=="artist"&&normalize(it.title).isNotBlank() }.distinctBy { normalize(it.title) }
        if(artists.size<=6)return artists
        // Keep the newest explicit choice, rotating the remaining catalogue budget daily.
        return listOf(artists.first())+artists.drop(1).shuffled(Random((day+variation+artists.joinToString { it.key }).hashCode())).take(5)
    }
    fun catalogueArtists(preferences:List<ArtistPreference>,seeds:List<Row>):List<ArtistPreference> {
        val explicit=seeds.take(2).mapNotNull { seed -> preferences.find { normalize(it.name)==normalize(seed.title) } }
        return (explicit+preferences).distinctBy { normalize(it.name) }.take(6)
    }
    fun tasteKey(tracks:List<Row>,artists:List<Row>):String = MessageDigest.getInstance("SHA-256").digest(
        ("artist-seeds-v1|"+tracks.map { it.key+":"+normalize(it.artist) }.sorted().joinToString("|")+"|"+artists.map { it.key+":"+normalize(it.title) }.joinToString("|")).toByteArray()
    ).joinToString(""){"%02x".format(it.toInt() and 255)}
    fun build(day: String, now: Long, favourites: List<Row>, recent: List<Row>, history: List<ListenEvent>, discoveries: List<Row>, variation: String = "", favouriteArtists:List<Row> = emptyList()): List<DailyMix> {
        val familiar=seeds(favourites,recent,history,now)
        val preferences=preferences(favourites,recent,history,now,favouriteArtists)
        if(familiar.isEmpty()&&preferences.isEmpty())return emptyList()
        val score=weights(favourites,recent,history,now)
        val count=preferences.size.coerceIn(1,3)
        val favouriteKeys=favourites.map { it.key }.toSet()
        val familiarKeys=familiar.map { recordingKey(it) }.toSet()
        // Familiar IDs win over alternate album editions of the same recording.
        val pool=(familiar+discoveries.filter(::usable)).distinctBy { it.key }.distinctBy(::recordingKey)
        val owners=pool.associate { row -> row.key to preferences.indexOfFirst { artistMatches(row.artist,it.name) } }
        val random=Random((day+variation+familiar.map { it.key }.sorted().joinToString("|")).hashCode())
        fun ranked(rows: List<Row>) = rows.map { row ->
            row to -ln(random.nextDouble().coerceAtLeast(1e-12))/(score[row.key]?:1.2)
        }.sortedBy { it.second }.map { it.first }
        val mixes=mutableListOf<DailyMix>()
        val used=mutableSetOf<String>()
        for(slot in 0 until count) {
            val group=pool.filter { row ->
                val owner=owners[row.key]?:-1
                recordingKey(row) !in used && when {
                    preferences.isEmpty()->row in familiar
                    slot==0->owner>=0
                    else->owner>=0&&owner%(count-1)==slot-1
                }
            }
            val known=group.filter { recordingKey(it) in familiarKeys }
            val fresh=group.filter { recordingKey(it) !in familiarKeys }
            val anchors=preferences.take(3).mapNotNull { artist -> known.firstOrNull { artistMatches(it.artist,artist.name) } }
            val preferred=(anchors+ranked(known.filter { it.key in favouriteKeys })+ranked(known.filter { it.key !in favouriteKeys })).distinctBy { it.key }
            val target=30
            val selectedKnown=preferred.take(minOf(known.size,12))
            val artistAnchors=favouriteArtists.mapNotNull { artist -> fresh.firstOrNull { artistMatches(it.artist,artist.title) } }
            val selectedFresh=(artistAnchors+ranked(fresh)).distinctBy { it.key }.take(target-selectedKnown.size)
            val extraKnown=preferred.drop(selectedKnown.size).take(target-selectedKnown.size-selectedFresh.size)
            val remaining=(selectedKnown+selectedFresh+extraKnown).shuffled(random).toMutableList()
            val tracks=mutableListOf<Row>()
            // Spread artists through the sequence when the group contains several.
            while(remaining.isNotEmpty()) {
                val previous=tracks.lastOrNull()?.artist?.let(::normalize)
                val index=remaining.indexOfFirst { normalize(it.artist)!=previous }.coerceAtLeast(0)
                tracks.add(remaining.removeAt(index))
            }
            if(tracks.isEmpty())continue
            val labels=preferences.filter { artist -> tracks.any { artistMatches(it.artist,artist.name) } }.map { it.name }
            used.addAll(tracks.map(::recordingKey))
            val signature=MessageDigest.getInstance("SHA-256").digest((day+tracks.joinToString("|") { it.key }).toByteArray())
                .take(6).joinToString("") { "%02x".format(it.toInt() and 255) }
            mixes.add(DailyMix("daily:$day:$signature:${slot+1}","Daily Mix ${slot+1}",labels,tracks))
        }
        return mixes
    }
}
