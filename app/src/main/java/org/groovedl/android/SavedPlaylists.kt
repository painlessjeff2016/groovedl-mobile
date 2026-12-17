package org.groovedl.android

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Occurrences identify entries, not recordings. Identical tracks can be moved/deleted independently. */
data class SavedPlaylist(val id:String,val title:String,val createdAt:Long,val tracks:List<Row>,val occurrenceIds:List<String> = tracks.map{uuid()},val revision:Long=0) {
    val row get()=Row("saved",id,title,"${tracks.size} songs",artwork=tracks.firstOrNull{it.artwork.isNotBlank()}?.artwork.orEmpty())
    fun json()=JSONObject().put("id",id).put("title",title).put("createdAt",createdAt)
        .put("tracks",JSONArray().apply{tracks.forEach{put(JSONObject(it.storageJson()))}}).put("occurrenceIds",JSONArray(occurrenceIds))
    companion object {
        fun parse(json:JSONObject):SavedPlaylist {
            val tracks=json.getJSONArray("tracks").objects().map{Row.storageSaved(it.toString())}
            val ids=json.optJSONArray("occurrenceIds")?.let{a->(0 until a.length()).map{a.getString(it)}}?:tracks.map{uuid()}
            return SavedPlaylist(json.getString("id"),json.getString("title"),json.getLong("createdAt"),tracks,ids)
        }
    }
}
class SavedPlaylists(context:Context,val scope:String=LocalMusicDatabase.UNOWNED) {
    val database=LocalMusicDatabase(context)
    fun list():List<Row> = database.playlistRows(scope)
    private fun key(id:String):String=id.removePrefix("saved:").also{try{java.util.UUID.fromString(it)}catch(_:Exception){throw UserError("Invalid playlist identifier.")}}
    fun getIfSaved(mediaId:String):SavedPlaylist?=if(mediaId.startsWith("saved:"))get(mediaId)else null
    fun get(mediaId:String):SavedPlaylist?=database.snapshot(scope,"playlist",key(mediaId))?.let {load(it.first,it.second)}
    private fun load(r:LocalRecord,entries:List<LocalEntry>):SavedPlaylist {
        val o=jsonObject(r.payload)
        return SavedPlaylist(r.id,o.text("title"),o.number("createdAt"),entries.map{Row.storageSaved(it.payload)},entries.map{it.id},r.revision)
    }
    fun save(title:String,tracks:List<Row>):SavedPlaylist {
        val name=title.trim();validate(name,tracks)
        val id=uuid();val payload=JSONObject().put("id",id).put("title",name).put("createdAt",System.currentTimeMillis()).toString()
        database.replace(scope,"playlist",id,payload,tracks.map{LocalEntry(uuid(),it.storageJson())},expected=0)
        return get(id)!!
    }
    private fun validate(name:String,tracks:List<Row>) {
        if(name.isEmpty()||name.length>500)throw UserError("Choose a playlist name of up to 500 characters.")
        if(tracks.isEmpty()||tracks.any{it.kind!="track"||it.id.isBlank()})throw UserError("Choose playable tracks.")
    }
    fun rename(id:String,title:String):SavedPlaylist {
        val old=get(id)?:throw UserError("Playlist no longer exists.")
        validate(title.trim(),old.tracks)
        val record=database.get(scope,"playlist",old.id)!!
        database.replace(scope,"playlist",old.id,jsonEncode(jsonObject(record.payload)+("title" to jsonText(title.trim()))),expected=old.revision)
        return get(id)!!
    }
    /** Caller supplies retained occurrence IDs; new IDs mean additions. No index/track-based deduplication. */
    fun edit(id:String,expectedRevision:Long,entries:List<LocalEntry>):SavedPlaylist {
        val old=database.get(scope,"playlist",key(id))?:throw UserError("Playlist no longer exists.")
        entries.forEach{if(Row.storageSaved(it.payload).kind!="track")throw UserError("Not a track")}
        database.replace(scope,"playlist",old.id,old.payload,entries,expectedRevision)
        return get(id)!!
    }
    fun delete(id:String) {
        val old=database.get(scope,"playlist",key(id))?:return
        database.replace(scope,"playlist",old.id,old.payload,emptyList(),old.revision,true)
    }
}
