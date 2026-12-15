package org.groovedl.android

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

class UserError(message: String) : Exception(message)
object UrlPolicy {
    fun https(value: String): String {
        val u = try { URI(value.trim()) } catch (_: Exception) { throw UserError("Invalid HTTPS address.") }
        if (u.scheme != "https" || u.host.isNullOrBlank() || u.rawUserInfo != null || u.rawFragment != null) throw UserError("An HTTPS address without embedded credentials is required.")
        return u.toASCIIString()
    }
    fun base(value: String): String {
        val clean = https(value)
        if (URI(clean).rawQuery != null) throw UserError("Use an addon base or manifest URL without query parameters.")
        return clean.removeSuffix("/").removeSuffix("/manifest.json").removeSuffix("/")
    }
    fun sameOrigin(a: String, b: String): Boolean = try {
        val x = URI(a); val y = URI(b)
        x.scheme == "https" && y.scheme == "https" && x.host.equals(y.host, true) && (if (x.port < 0) 443 else x.port) == (if (y.port < 0) 443 else y.port)
    } catch (_: Exception) { false }
}
data class Profile(val token: String, val base: String, val quality: String, val settings: JSONObject) {
    fun json() = JSONObject().put("schema", 1).put("accountToken", token).put("addonUrl", base).put("quality", quality).put("settings", settings)
    companion object {
        fun parse(value: JSONObject): Profile {
            val token = value.optString("accountToken")
            if (value.optInt("schema") != 1 || token.isBlank() || token.length > 16384 || token.any { it.isWhitespace() }) throw UserError("This is not a valid GrooveDL private setup file.")
            val quality = value.optString("quality", "LOSSLESS")
            if (quality !in setOf("LOSSLESS", "HIRES", "MAX", "HIGH", "LOW")) throw UserError("Unsupported Tido audio quality.")
            return Profile(token, UrlPolicy.base(value.optString("addonUrl")), quality, value.optJSONObject("settings") ?: JSONObject())
        }
    }
}
data class ArtistRef(val id:String,val name:String) {
    fun json()=JSONObject().put("id",id).put("name",name)
}
data class Row(val kind: String, val id: String, val title: String, val artist: String = "", val album: String = "", val artwork: String = "", val duration: Long = 0, val albumId:String="", val artists:List<ArtistRef> = emptyList()) {
    val key get() = "$kind:$id"
    fun json() = JSONObject().put("kind", kind).put("id", id).put("title", title).put("artist", artist).put("album", album).put("artwork", artwork).put("durationMs", duration).apply {
        if(albumId.isNotBlank())put("albumId",albumId)
        if(artists.isNotEmpty())put("artistRefs",JSONArray().apply { artists.forEach { put(it.json()) } })
    }
    companion object {
        fun saved(j: JSONObject) = Row(j.getString("kind"), j.getString("id"), j.getString("title"), j.optString("artist"), j.optString("album"), j.optString("artwork"), j.optLong("durationMs"),j.optString("albumId"),j.optJSONArray("artistRefs")?.objects().orEmpty().mapNotNull { ref -> ref.optString("id").takeIf { it.isNotBlank() }?.let { ArtistRef(it,ref.optString("name")) } })
        fun catalog(j: JSONObject, kind: String, parent: JSONObject? = null): Row {
            val artwork = j.optString("artworkURL", parent?.optString("artworkURL") ?: "").let { try { if (it.isBlank()) "" else UrlPolicy.https(it) } catch (_: Exception) { "" } }
            val album = when (val a = j.opt("album")) { is String -> a; is JSONObject -> a.optString("title"); else -> if (kind == "track") parent?.optString("title") ?: "" else "" }
            val artists = j.optJSONArray("artists")?.let { a -> (0 until a.length()).map { i -> when (val v = a.get(i)) { is JSONObject -> v.optString("name"); else -> v.toString() } }.filter { it.isNotBlank() }.joinToString(", ") }
            val refs=(j.optJSONArray("artists")?.objects().orEmpty()+listOfNotNull(j.optJSONObject("artist"))).mapNotNull { ref ->
                ref.optString("id").takeIf { it.isNotBlank() }?.let { ArtistRef(it,ref.optString("name",ref.optString("title"))) }
            }.distinctBy { it.id }.ifEmpty {
                j.optString("artistId").takeIf { it.isNotBlank() }?.let { listOf(ArtistRef(it,j.optString("artist"))) }.orEmpty()
            }
            val albumId=j.optJSONObject("album")?.optString("id")?.takeIf { it.isNotBlank() }?:j.optString("albumId")
            return Row(kind, j.get("id").toString(), j.optString("title", j.optString("name", "Untitled")), artists?.ifBlank { null } ?: j.optJSONObject("artist")?.optString("name") ?: j.optString("artist", parent?.optString("artist") ?: ""), album, artwork, (j.optDouble("duration", 0.0).takeIf { it.isFinite() && it > 0 }?.times(1000)?.toLong() ?: 0), albumId, refs)
        }
    }
}
fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
data class StreamInfo(val url: String, val mime: String?, val quality: QualityReport = QualityReport())
