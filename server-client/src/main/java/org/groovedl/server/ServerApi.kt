package org.groovedl.server

import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

class TransportFailure : Exception("GrooveDL Server transport failed.")
class InputFailure : Exception("Invalid server authentication input.")
class UnsupportedContract : Exception("Unsupported GrooveDL Server contract.")
class ServerFailure(val status: Int, val code: String, val retrySeconds: Long? = null) :
    Exception("GrooveDL Server rejected request (" + status + ").")

class BearerToken internal constructor(internal val value: String) {
    override fun toString() = "[server credential]"
    companion object {
        internal fun parse(value: String): BearerToken {
            if (!Regex("[0-9a-f]{64}").matches(value)) throw ProtocolFailure()
            return BearerToken(value)
        }
    }
}
class ServerRequest(val origin: ServerOrigin, val method: String, val path: String,
                    internal val headers: Map<String, String>, internal val body: ByteArray?,
                    internal val responseLimit: Int = 4 * 1024 * 1024) {
    override fun toString() = "[server request]"
}
class ServerResponse(val status: Int, val headers: Map<String, List<String>>, val body: ByteArray) {
    override fun toString() = "[server response]"
    fun one(name: String): String? {
        val values = headers.filterKeys { it.equals(name, true) }.values.flatten()
        return values.singleOrNull()
    }
}
fun interface ServerTransport { fun execute(request: ServerRequest): ServerResponse }

/** Fresh dedicated client: no provider interceptors, cookie jar, redirects, authenticators or retries. */
class HttpsServerTransport private constructor(client: OkHttpClient) : ServerTransport {
    private class ExchangeGuard { val sent = java.util.concurrent.atomic.AtomicBoolean(false) }
    private val client = client.newBuilder().addNetworkInterceptor { chain ->
        val guard = chain.request().tag(ExchangeGuard::class.java) ?: throw ProtocolFailure()
        // retryOnConnectionFailure(false) does not disable every HTTP follow-up (notably 503/0).
        // Stop a second exchange before CallServerInterceptor can send headers or a password.
        if (guard.sent.getAndSet(true)) throw ProtocolFailure()
        chain.proceed(chain.request())
    }.build()
    constructor() : this(OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build())
    internal companion object {
        fun synthetic(client: OkHttpClient): HttpsServerTransport {
            require(!client.followRedirects && !client.followSslRedirects && !client.retryOnConnectionFailure)
            require(client.cookieJar === CookieJar.NO_COOKIES)
            return HttpsServerTransport(client)
        }
    }
    override fun execute(request: ServerRequest): ServerResponse {
        require(request.path.startsWith("/api/v1/") && !request.path.contains('#'))
        require(request.responseLimit in 1..20971520)
        require(!request.path.contains('?') || Regex("/api/v1/((favourites|profiles|library|songs)(/changes)?|media/mappings/changes|history/changes)\\?after=(0|[1-9][0-9]*)").matches(request.path))
        val builder = Request.Builder().url(request.origin.value + request.path).tag(ExchangeGuard::class.java, ExchangeGuard())
        request.headers.forEach { (k, v) -> builder.header(k, v) }
        val bytes = request.body ?: if (request.method in setOf("POST", "DELETE", "PUT", "PATCH")) ByteArray(0) else null
        val body = bytes?.let { payload -> object : okhttp3.RequestBody() {
            override fun contentType() = if (request.body != null) "application/json".toMediaType() else null
            override fun contentLength() = payload.size.toLong()
            override fun isOneShot() = true
            override fun writeTo(sink: okio.BufferedSink) { sink.write(payload) }
        } }
        builder.method(request.method, body)
        try {
            client.newCall(builder.build()).execute().use { response ->
                // No credential redirect, including same-origin redirects.
                if (response.isRedirect) throw ProtocolFailure()
                val output = java.io.ByteArrayOutputStream()
                response.body?.byteStream()?.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer); if (count < 0) break
                        if (output.size() + count > request.responseLimit) throw ProtocolFailure()
                        output.write(buffer, 0, count)
                    }
                }
                return ServerResponse(response.code, response.headers.toMultimap(), output.toByteArray())
            }
        } catch (e: ProtocolFailure) { throw e }
        catch (_: Exception) { throw TransportFailure() }
    }
}

data class DatasetIdentity(val deployment: String, val generation: String) {
    companion object {
        fun parse(v: JsonValue): DatasetIdentity {
            val o = v.objectFields()
            return DatasetIdentity(uuid4(o.string("deployment_id")), uuid4(o.string("generation")))
        }
    }
}
internal fun uuid4(s: String): String {
    if (!Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(s)) throw ProtocolFailure()
    return s
}
internal fun opaque(s: String) = s.takeIf { it.isNotEmpty() } ?: throw ProtocolFailure()
data class ResourceBudget(val mutations: Long, val page: Long, val metadataBytes: Long, val requestBytes: Long, val kinds: List<String>, val playlistOccurrences: Long? = null, val identity: String? = null)
data class Capabilities(val version: String, val serverVersion: String, val mobileReady: Boolean,
                        val resources: Map<String, ResourceBudget>, val responseLimit: Long,
                        val features: Map<String, Boolean>, val blockedIssues: List<Long>, val extensions:Map<String,JsonValue> = emptyMap()) {
    companion object {
        fun parse(v: JsonValue): Capabilities {
            val o = v.objectFields()
            if (o.string("contract_version") != "0.4.5-draft" || o.long("api_version") != 1L) throw UnsupportedContract()
            val resources = o.required("resources").objectFields().mapValues { (_, v) ->
                val r = v.objectFields()
                ResourceBudget(r.long("mutations"), r.long("page"), r.long("metadata_bytes"), r.long("request_bytes"),
                    (r.required("kinds") as? JsonValue.Arr)?.items?.map { it.string() } ?: throw ProtocolFailure(), r["playlist_occurrences"]?.let { ExactJson.int64(it) }, r["identity"]?.string())
                    .also { if (listOf(it.mutations, it.page, it.metadataBytes, it.requestBytes).any { n -> n <= 0 }) throw ProtocolFailure() }
            }
            if (!resources.keys.containsAll(listOf("favourites", "profiles", "library", "songs"))) throw UnsupportedContract()
            val features = o.required("features").objectFields().mapValues { it.value.boolean() }
            if (listOf("dataset_generation", "structured_auth_errors", "strict_auth_credentials").any { features[it] != true }) throw UnsupportedContract()
            val auth = o.required("authentication").objectFields()
            if (auth.long("schema_version") != 1L || auth.string("app_session_lifetime") != "until_revoked" ||
                auth.bool("refresh_supported") || !auth.bool("startup_activation_required") ||
                auth.string("expiry_timestamp_unit") != "unix_seconds" || auth.long("request_bytes") != 2097152L ||
                auth.long("retry_after_seconds") != 300L) throw UnsupportedContract()
            return Capabilities(o.string("contract_version"), o.string("server_version"), o.bool("mobile_sync_ready"),
                resources, o.long("response_byte_limit"), features,
                (o.required("blocking_issues") as? JsonValue.Arr)?.items?.map { ExactJson.int64(it, true) } ?: throw ProtocolFailure(),
                listOf("media_identity","listening_history","taste_preferences").mapNotNull{k->o[k]?.let{k to ExactJson.parse(bytes(it))}}.toMap())
        }
    }
}
data class Discovery(val origin: ServerOrigin, val dataset: DatasetIdentity, val capabilities: Capabilities)
class Issuance(val token: BearerToken, val user: String, val device: String) {
    override fun toString() = "[server issuance]"
    companion object {
        fun parse(v: JsonValue, registration: Boolean): Issuance {
            val o = v.objectFields()
            if (o.keys != setOf("token", "user_id", "device_id", "session_kind", "expires_at") ||
                o.string("session_kind") != "app" || o.required("expires_at") !== JsonValue.Null) throw ProtocolFailure()
            val user = opaque(o.string("user_id")); if (registration) uuid4(user)
            return Issuance(BearerToken.parse(o.string("token")), user, uuid4(o.string("device_id")))
        }
    }
}
data class Me(val user: String, val device: String, val username: String, val role: String) {
    companion object {
        fun parse(v: JsonValue): Me {
            val o = v.objectFields()
            if (o.keys != setOf("id", "device_id", "username", "role")) throw ProtocolFailure()
            if (!Regex("[A-Za-z0-9_-]{3,64}").matches(o.string("username")) || o.string("role") !in setOf("user", "admin")) throw ProtocolFailure()
            return Me(opaque(o.string("id")), opaque(o.string("device_id")), o.string("username"), o.string("role"))
        }
    }
}
data class ServerDevice(val id: String, val name: String, val kind: String, val expiresAtSeconds: Long?,
                        val expired: Boolean, val createdAt: String, val revokedAt: String?, val lastSeenAt: String?) {
    companion object {
        fun parse(v: JsonValue): ServerDevice {
            val o = v.objectFields()
            if (o.keys != setOf("id","name","created_at","revoked_at","session_kind","last_seen_at","expires_at","expired")) throw ProtocolFailure()
            if (o.string("session_kind") !in setOf("app", "browser")) throw ProtocolFailure()
            fun nullable(k: String) = if (o.required(k) === JsonValue.Null) null else o.string(k)
            return ServerDevice(opaque(o.string("id")), o.string("name"), o.string("session_kind"),
                if (o.required("expires_at") === JsonValue.Null) null else o.long("expires_at"), o.bool("expired"),
                o.string("created_at"), nullable("revoked_at"), nullable("last_seen_at"))
        }
    }
}
class LoginInput(val username: String, internal val password: String, val device: String, internal val invitation: String? = null) {
    override fun toString() = "[server login input]"
    internal fun json(): JsonValue {
        fun utf8(s: String) = try { Charsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(s)).remaining() } catch (_: Exception) { throw InputFailure() }
        if (!Regex("[A-Za-z0-9_-]{3,64}").matches(username) || utf8(password) !in 12..256 ||
            utf8(device) > 128 || device.all(::rustWhitespace)) throw InputFailure()
        val fields = linkedMapOf("username" to ExactJson.text(username), "password" to ExactJson.text(password), "device" to ExactJson.text(device))
        if (invitation != null) fields["invitation"] = ExactJson.text(invitation)
        if (invitation != null) utf8(invitation)
        return JsonValue.Obj(fields)
    }
}
internal fun rustWhitespace(c: Char) = c in '\u0009'..'\u000d' || c in "\u0020\u0085\u00a0\u1680\u2028\u2029\u202f\u205f\u3000" || c in '\u2000'..'\u200a'

class ServerApi(private val origin: ServerOrigin, private val transport: ServerTransport) {
    private fun call(path: String, method: String = "GET", token: BearerToken? = null, body: JsonValue? = null): JsonValue {
        val headers = linkedMapOf("Accept" to "application/json")
        if (token != null) headers["Authorization"] = "Bearer " + token.value
        val bytes = body?.let { ExactJson.encode(it).toByteArray(Charsets.UTF_8) }
        if (bytes != null) { if (bytes.size > 2097152) throw InputFailure(); headers["Content-Type"] = "application/json" }
        val r = transport.execute(ServerRequest(origin, method, path, headers, bytes))
        if (r.body.size > 4 * 1024 * 1024 || r.one("Cache-Control") != "no-store" ||
            r.one("Content-Type")?.substringBefore(';')?.trim()?.equals("application/json", true) != true) throw ProtocolFailure()
        val value = ExactJson.parse(r.body)
        if (r.status == 200) return value
        val codes = mapOf(400 to "invalid_request",401 to "unauthorized",403 to "forbidden",404 to "not_found",409 to "conflict",
            413 to "body_too_large",415 to "unsupported_media_type",422 to "invalid_json",429 to "rate_limited",500 to "internal_error")
        val messages = mapOf(400 to "Invalid request.",401 to "Authentication required.",403 to "Access denied.",404 to "Not found.",
            409 to "Request conflict.",413 to "Request body too large.",415 to "Unsupported media type.",422 to "Invalid JSON fields.",
            429 to "Too many requests.",500 to "Internal server error.")
        val outer = value.objectFields(); val error = outer.required("error").objectFields()
        if (outer.keys != setOf("error") || error.keys != setOf("code","message") ||
            error.string("code") != codes[r.status] || error.string("message") != messages[r.status]) throw ProtocolFailure()
        throw ServerFailure(r.status, error.string("code"), if (r.status == 429) RetryAfter.seconds(r.one("Retry-After")) else null)
    }
    fun dataset() = DatasetIdentity.parse(call("/api/v1/dataset"))
    fun capabilities() = Capabilities.parse(call("/api/v1/capabilities"))
    fun discover(): Discovery = Discovery(origin, dataset(), Capabilities.parse(call("/api/v1/capabilities")))
    fun login(input: LoginInput): Issuance = Issuance.parse(call(if (input.invitation == null) "/api/v1/login" else "/api/v1/register", "POST", body = input.json()), input.invitation != null)
    fun me(token: BearerToken) = Me.parse(call("/api/v1/me", token = token))
    fun devices(token: BearerToken): List<ServerDevice> =
        (call("/api/v1/devices", token = token) as? JsonValue.Arr)?.items?.map(ServerDevice::parse) ?: throw ProtocolFailure()
    fun revoke(token: BearerToken, device: String) {
        opaque(device)
        revoked(call("/api/v1/devices/" + URLEncoder.encode(device, "UTF-8").replace("+","%20"), "DELETE", token))
    }
    fun logout(token: BearerToken) = revoked(call("/api/v1/logout", "POST", token))
    fun revokeOthers(token: BearerToken): Long = count(call("/api/v1/devices/revoke-others", "POST", token), "revoked")
    fun clearInactive(token: BearerToken): Long = count(call("/api/v1/devices/inactive", "DELETE", token), "removed")
    private fun count(v: JsonValue, key: String): Long { val o = v.objectFields(); if (o.keys != setOf(key)) throw ProtocolFailure(); return o.long(key) }
    private fun revoked(v: JsonValue) { val o = v.objectFields(); if (o.keys != setOf("status") || o.string("status") != "revoked") throw ProtocolFailure() }
}
