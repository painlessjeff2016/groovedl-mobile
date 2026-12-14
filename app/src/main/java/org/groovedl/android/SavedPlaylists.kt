package org.groovedl.android

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class SavedPlaylist(val id:String,val title:String,val createdAt:Long,val tracks:List<Row>) {
    val row get()=Row("saved",id,title,"${tracks.size} songs",artwork=tracks.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty())
    fun json()=JSONObject().put("id",id).put("title",title).put("createdAt",createdAt)
        .put("tracks",JSONArray().apply { tracks.forEach { put(it.json()) } })
    companion object {
        fun parse(json:JSONObject):SavedPlaylist {
            val id=json.getString("id")
            if(!Regex("[0-9a-f-]{36}").matches(id))throw UserError("Invalid saved playlist.")
            val tracks=json.getJSONArray("tracks").objects().map { Row.saved(it) }
            if(tracks.isEmpty()||tracks.size>500||tracks.any { it.kind!="track"||it.id.isBlank() })throw UserError("Invalid saved playlist tracks.")
            return SavedPlaylist(id,json.getString("title"),json.getLong("createdAt"),tracks)
        }
    }
}

/** Independent snapshots: no reference to the rotating mix cache and no stream URLs. */
class SavedPlaylists(context:Context) {
    private val directory=File(context.filesDir,"saved-playlists")
    private val prefs=context.getSharedPreferences("saved_playlist_index",Context.MODE_PRIVATE)
    @Volatile private var index:List<Row> = try {
        JSONArray(prefs.getString("rows","[]")).objects().map { Row.saved(it) }
    } catch(_:Exception){emptyList()}
    init {
        // Recover a completed atomic snapshot if the process died before indexing it.
        val retained=index.filter { runCatching { file(it.id).baseFile.exists() }.getOrDefault(false) }
        val known=retained.map { it.id }.toSet()
        val recovered=directory.listFiles().orEmpty().filter { it.extension=="json"&&it.nameWithoutExtension !in known }
            .sortedByDescending { it.lastModified() }.take((100-retained.size).coerceAtLeast(0)).mapNotNull {
                try { get(it.nameWithoutExtension)?.row } catch(_:Exception){null}
            }
        if(recovered.isNotEmpty()||retained.size!=index.size) {
            index=recovered+retained
            prefs.edit().putString("rows",JSONArray().apply { index.forEach { put(it.json()) } }.toString()).apply()
        }
    }
    fun list():List<Row> = index.toList()
    private fun file(id:String):AtomicFile {
        if(!Regex("[0-9a-f-]{36}").matches(id))throw UserError("Invalid playlist identifier.")
        return AtomicFile(File(directory,"$id.json"))
    }
    fun getIfSaved(mediaId:String):SavedPlaylist?=if(mediaId.startsWith("saved:"))get(mediaId)else null
    @Synchronized fun get(mediaId:String):SavedPlaylist? {
        val id=mediaId.removePrefix("saved:")
        val target=file(id)
        if(!target.baseFile.exists())return null
        if(target.baseFile.length()>2*1024*1024)throw UserError("Saved playlist is too large to read.")
        return try { SavedPlaylist.parse(JSONObject(target.openRead().bufferedReader().use { it.readText() })) }
        catch(e:UserError){throw e}catch(_:Exception){throw UserError("The saved playlist could not be read.")}
    }
    @Synchronized fun save(title:String,tracks:List<Row>):SavedPlaylist {
        if(index.size>=100)throw UserError("You can keep up to 100 playlists. Remove one before saving another.")
        val name=title.trim()
        if(name.length>500)throw UserError("Playlist names can contain up to 500 characters.")
        if(name.isEmpty()||tracks.isEmpty()||tracks.size>500||tracks.any { it.kind!="track"||it.id.isBlank() })throw UserError("Choose a name and between 1 and 500 tracks.")
        val snapshot=SavedPlaylist(UUID.randomUUID().toString(),name,System.currentTimeMillis(),tracks.map { it.copy() })
        write(snapshot);updateIndex(listOf(snapshot.row)+index)
        return snapshot
    }
    @Synchronized fun rename(id:String,title:String):SavedPlaylist {
        val old=get(id)?:throw UserError("Playlist no longer exists.")
        val name=title.trim();if(name.length>500)throw UserError("Playlist names can contain up to 500 characters.");if(name.isEmpty())throw UserError("Enter a playlist name.")
        val updated=old.copy(title=name);write(updated)
        updateIndex(index.map { if(it.id==old.id)updated.row else it });return updated
    }
    @Synchronized fun delete(id:String) {
        val key=id.removePrefix("saved:");val target=file(key)
        target.delete()
        if(target.baseFile.exists())throw UserError("Could not remove this playlist.")
        updateIndex(index.filter { it.id!=key })
    }
    private fun write(playlist:SavedPlaylist) {
        if(!directory.isDirectory&&!directory.mkdirs())throw UserError("Could not create the playlist folder.")
        val bytes=playlist.json().toString().toByteArray(Charsets.UTF_8)
        if(bytes.size>2*1024*1024)throw UserError("This playlist contains too much metadata to save.")
        val target=file(playlist.id)
        val output=try { target.startWrite() } catch(_:Exception){throw UserError("Could not open the playlist for saving.")}
        try { output.write(bytes);target.finishWrite(output) }
        catch(_:Exception){target.failWrite(output);throw UserError("Could not save this playlist.")}
    }
    private fun updateIndex(rows:List<Row>) {
        val json=JSONArray().apply { rows.forEach { put(it.json()) } }.toString()
        if(!prefs.edit().putString("rows",json).commit())throw UserError("The playlist file was saved, but its library entry could not be updated.")
        index=rows.toList()
    }
}
