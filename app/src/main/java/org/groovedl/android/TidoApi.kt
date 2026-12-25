package org.groovedl.android

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class TidoApi(val store: SessionStore, private val networkAllowed:Boolean=true) {
    companion object {
        const val ADDON = "com.yourname.tidal.hifi"
        const val VERIFY = "https://eclipsemusic.app/api/auth/mobile/verify"
        const val ACCESS = "https://api.eclipsemusic.app/api/addon-access/token"
    }
    private val client = OkHttpClient.Builder().addInterceptor { chain -> if(!networkAllowed)throw UserError("This isolated synthetic pilot forbids provider requests.");chain.proceed(chain.request()) }.connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
    private var access = ""
    private var accessUntil = 0L
    private var verifiedUntil = 0L
    private var verifiedToken = ""
    private var authToken = ""
    val rows = ConcurrentHashMap<String, Row>()
    val mediaClient: OkHttpClient = client.newBuilder().followRedirects(true).followSslRedirects(false).addNetworkInterceptor { chain ->
        val request = chain.request(); val builder = request.newBuilder().removeHeader("Authorization").removeHeader("X-Eclipse-Access").header("User-Agent", "GrooveDL-Android/0.1")
        val profile = store.get()
        if (profile != null && UrlPolicy.sameOrigin(request.url.toString(), profile.base)) builder.header("X-Eclipse-Access", accessToken())
        chain.proceed(builder.build())
    }.build()
    private fun json(url: String, headers: Map<String, String> = emptyMap(), post: Boolean = false): JSONObject {
        try {
            val builder = Request.Builder().url(UrlPolicy.https(url)).header("Accept", "application/json").header("User-Agent", "GrooveDL-Android/0.1")
            headers.forEach { (k, v) -> builder.header(k, v) }
            if (post) builder.method("POST", ByteArray(0).toRequestBody(null))
            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) throw UserError(when (response.code) { 401, 403 -> "Eclipse/Tido denied access. Import an updated login and check addon access."; 429 -> "Tido is rate limited. Please wait before trying again."; else -> "Eclipse/Tido returned HTTP ${response.code}." })
                val body = response.body ?: throw UserError("Empty provider response.")
                val output = ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    while (true) { val n = input.read(buffer); if (n < 0) break; if (output.size() + n > 4 * 1024 * 1024) throw UserError("Provider response is too large."); output.write(buffer, 0, n) }
                }
                return JSONObject(output.toString("UTF-8"))
            }
        } catch (e: UserError) { throw e } catch (_: Exception) { throw UserError("Could not reach Eclipse/Tido. Check your connection.") }
    }
    fun verify(token: String): String {
        val j = json(VERIFY, mapOf("Authorization" to "Bearer $token"))
        val renewed = j.optString("token", token)
        if (!j.optBoolean("success") || j.optJSONObject("user") == null || renewed.isBlank() || renewed.length > 16384 || renewed.any { it.isWhitespace() }) throw UserError("Eclipse could not verify this login.")
        return renewed
    }
    fun importProfile(profile: Profile) {
        val generation = store.generation.get()
        val token = verify(profile.token)
        if (json(profile.base + "/manifest.json").optString("id") != ADDON) throw UserError("This addon is not the Eclipse Tido provider.")
        store.replace(profile.copy(token = token), generation); synchronized(this) { access = ""; accessUntil = 0; verifiedUntil = 0; verifiedToken = "" }
    }
    /** Lyrics and streams must share one rolling-session renewal, not rotate each other's token. */
    @Synchronized private fun accountToken():String {
        val profile=store.get()?:throw UserError("Import your Eclipse account on the phone first.")
        if(verifiedToken==profile.token&&verifiedUntil>System.currentTimeMillis())return verifiedToken
        val generation=store.generation.get()
        val renewed=verify(profile.token)
        if(generation!=store.generation.get())throw UserError("The account changed. Please retry.")
        store.rotate(profile.token,renewed)
        verifiedToken=renewed;verifiedUntil=System.currentTimeMillis()+300000
        return renewed
    }
    @Synchronized fun accessToken(): String {
        val profile = store.get() ?: throw UserError("Import your Eclipse account on the phone first.")
        if (authToken == profile.token && accessUntil > System.currentTimeMillis() + 30000) return access
        val generation = store.generation.get()
        val account=accountToken()
        val j = json(ACCESS.toHttpUrl().newBuilder().addQueryParameter("addon", ADDON).build().toString(), mapOf("Authorization" to "Bearer $account"), true)
        if (generation != store.generation.get()) throw UserError("The account changed. Please retry.")
        val token = j.optString("token")
        val expires = if (j.has("expiresAt")) j.optDouble("expiresAt") * 1000 else System.currentTimeMillis() + j.optDouble("expiresIn", 300.0) * 1000
        if (token.isBlank() || token.length > 16384 || token.any { it.isWhitespace() } || !expires.isFinite() || expires <= System.currentTimeMillis()) throw UserError("Eclipse did not grant valid addon access.")
        authToken = account; access = token; accessUntil = expires.toLong(); return token
    }
    fun request(resource: String, query: String? = null): JSONObject {
        val p = store.get() ?: throw UserError("Import your account on the phone first.")
        val url = (p.base + "/" + resource).toHttpUrl().newBuilder()
        p.settings.keys().forEach { key -> if (key != "quality") url.addQueryParameter(key, p.settings.get(key).toString()) }
        url.addQueryParameter("quality", p.quality); if (query != null) url.addQueryParameter("q", query.take(300))
        return json(url.build().toString(), mapOf("X-Eclipse-Access" to accessToken()))
    }
    fun catalog(j: JSONObject, field: String, kind: String, parent: JSONObject? = null): List<Row> = (j.optJSONArray(field)?.objects() ?: emptyList()).mapNotNull {
        try { FavouriteProjection.catalogue(Row.catalog(it, kind, parent)).also { row -> rows[row.key] = row } } catch (_: Exception) { null }
    }
    fun search(query: String, field: String = "tracks"): List<Row> = catalog(request("search", query), field, when (field) { "artists" -> "artist"; "albums" -> "album"; "playlists" -> "playlist"; else -> "track" })
    fun lyrics(row: Row): LyricsDocument {
        val generation=store.generation.get()
        val token=accountToken()
        val url="https://api.eclipsemusic.app/api/lyrics".toHttpUrl().newBuilder()
            .addQueryParameter("artist",row.artist).addQueryParameter("title",row.title).addQueryParameter("voices","1")
        if(row.duration>0)url.addQueryParameter("durationS",(row.duration/1000).toString())
        val result=LyricsDocument.parse(json(url.build().toString(),mapOf("Authorization" to "Bearer $token")))
        if(generation!=store.generation.get())throw UserError("The account changed. Please retry.")
        return result
    }
    fun children(row: Row): List<Row> {
        val j = request(row.kind + "/" + java.net.URLEncoder.encode(row.id, "UTF-8"))
        val children=if (row.kind == "artist") catalog(j, "albums", "album", j) else catalog(j, "tracks", "track", j)
        return children.map { CatalogNavigation.inherit(row,it).also { child -> rows[child.key]=child } }
    }
    fun relatedArtists(row:Row):List<Row> {
        val known=CatalogNavigation.knownArtists(row)
        if(known.isNotEmpty())return known.map { rows[it.key]?:it }
        if(row.artist.isBlank())throw UserError("This song has no artist information.")
        return CatalogNavigation.artistMatches(row,search(row.artist,"artists")).ifEmpty { throw UserError("No matching artist was found. Try searching for the artist directly.") }
    }
    fun relatedAlbums(row:Row):List<Row> {
        if(row.kind=="album")return listOf(row)
        if(row.albumId.isNotBlank())return listOf(rows["album:${row.albumId}"]?:Row("album",row.albumId,row.album.ifBlank { "Album" },row.artist,artwork=row.artwork,artists=row.artists))
        if(row.album.isBlank())throw UserError("This song has no album information.")
        val candidates=search(row.album,"albums")
        val credited=CatalogNavigation.albumMatches(row,candidates)
        if(credited.isNotEmpty())return credited
        // Compilations can be credited to Various Artists. Verify the actual recording ID
        // instead of treating a same-title album by a different artist as a valid relation.
        return CatalogNavigation.albumTitles(row,candidates).take(5).filter { album -> children(album).any { it.id==row.id } }
            .ifEmpty { throw UserError("No matching album was found. Try searching for the album directly.") }
    }
    fun stream(id: String): StreamInfo {
        val j = request("stream/" + java.net.URLEncoder.encode(id, "UTF-8"))
        if (j.optBoolean("encrypted")) throw UserError("Encrypted audio is unsupported. Select a stereo quality in Settings.")
        val url = UrlPolicy.https(j.optString("url"))
        // Tido sometimes omits manifest/container while serving DASH containing FLAC.
        // Probe a bounded prefix using the same origin-scoped authentication as playback.
        val probe = Request.Builder().url(url).header("Range", "bytes=0-4095").build()
        var response = mediaClient.newCall(probe).execute()
        if (response.code == 416) {
            response.close()
            response = mediaClient.newCall(probe.newBuilder().removeHeader("Range").build()).execute()
        }
        return response.use { media ->
            if (!media.isSuccessful) throw UserError("Tido audio is unavailable (HTTP ${media.code}). Try another quality.")
            val body = media.body ?: throw UserError("Tido returned an empty audio stream.")
            val prefix = body.byteStream().use { input ->
                val buffer = ByteArray(4096)
                var size = 0
                while (size < buffer.size) {
                    val count = input.read(buffer, size, buffer.size - size)
                    if (count < 0) break
                    size += count
                }
                buffer.copyOf(size)
            }
            if (prefix.isEmpty()) throw UserError("Tido returned an empty audio stream.")
            val mime = StreamFormat.detect(j, media.header("Content-Type"), prefix)
            StreamInfo(url, mime, QualityReport.fromProvider(j, mime))
        }
    }
    fun qualities(): List<Pair<String, String>> {
        val p = store.get() ?: return emptyList()
        val settings = json(p.base + "/manifest.json").optJSONArray("settings")?.objects() ?: return emptyList()
        return settings.find { it.optString("key") == "quality" }?.optJSONArray("options")?.objects()?.map { it.getString("value") to it.optString("label", it.getString("value")) } ?: emptyList()
    }
}
