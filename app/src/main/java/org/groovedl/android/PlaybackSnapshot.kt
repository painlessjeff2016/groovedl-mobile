package org.groovedl.android

import org.json.JSONArray
import org.json.JSONObject

data class PlaybackEntry(val track:Row,val radio:RadioSeed?=null) {
    fun json()=JSONObject().put("track",track.json()).apply { radio?.let { put("radio",it.json()) } }
}

/** Only canonical catalogue metadata is persisted, never prepared stream URLs or quality claims. */
data class PlaybackSnapshot(val entries:List<PlaybackEntry>,val index:Int=0,val positionMs:Long=0,
    val shuffle:Boolean=false,val repeat:Int=0,val order:List<Int> = entries.indices.toList()) {
    fun json()=JSONObject().put("schema",1).put("entries",JSONArray().apply { entries.forEach { put(it.json()) } })
        .put("index",index).put("positionMs",positionMs).put("shuffle",shuffle).put("repeat",repeat)
        .put("order",JSONArray(order))
    companion object {
        val EMPTY=PlaybackSnapshot(emptyList())
        fun legacy(rows:List<Row>)=PlaybackSnapshot(rows.filter { it.kind=="track" }.map { PlaybackEntry(it) })
        fun parse(json:JSONObject):PlaybackSnapshot {
            require(json.optInt("schema")==1){"Unsupported playback checkpoint"}
            val array=json.getJSONArray("entries");require(array.length()<=10000)
            val entries=(0 until array.length()).map { i ->
                val item=array.getJSONObject(i);val row=Row.saved(item.getJSONObject("track"))
                require(row.kind=="track"&&row.id.isNotBlank())
                // Optional recommendation context must never make an otherwise valid queue disappear.
                PlaybackEntry(row,item.optJSONObject("radio")?.let { runCatching { RadioSeed.parse(it) }.getOrNull() })
            }
            val repeat=json.optInt("repeat").takeIf { it in 0..2 }?:0
            if(entries.isEmpty())return EMPTY.copy(shuffle=json.optBoolean("shuffle"),repeat=repeat)
            val index=json.optInt("index").coerceIn(entries.indices)
            // Catalogue durations can differ from the actual recording; the prepared source
            // decides the final seek bounds, rather than silently changing the saved playhead.
            val position=json.optLong("positionMs").coerceIn(0,86_400_000)
            val stored=json.optJSONArray("order")
            val order=stored?.let { (0 until it.length()).map { i -> it.optInt(i,-1) } }
                ?.takeIf { it.size==entries.size&&it.toSet()==entries.indices.toSet() }?:entries.indices.toList()
            return PlaybackSnapshot(entries,index,position,json.optBoolean("shuffle"),repeat,order)
        }
    }
}
