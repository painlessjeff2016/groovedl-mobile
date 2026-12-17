package org.groovedl.server

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal fun fixture(name: String): JsonValue = ExactJson.parse(
    object {}.javaClass.classLoader!!.getResourceAsStream("contract/" + name)!!.use { it.readBytes() })
internal fun response(value: JsonValue, status: Int = 200, extra: Map<String,List<String>> = emptyMap()) =
    ServerResponse(status, mapOf("Content-Type" to listOf("application/json"), "Cache-Control" to listOf("no-store")) + extra,
        ExactJson.encode(value).toByteArray())
internal fun failure(status: Int, retry: String? = null): ServerResponse {
    val messages = mapOf(400 to ("invalid_request" to "Invalid request."),401 to ("unauthorized" to "Authentication required."),
        403 to ("forbidden" to "Access denied."),404 to ("not_found" to "Not found."),409 to ("conflict" to "Request conflict."),
        413 to ("body_too_large" to "Request body too large."),415 to ("unsupported_media_type" to "Unsupported media type."),
        422 to ("invalid_json" to "Invalid JSON fields."),429 to ("rate_limited" to "Too many requests."),
        500 to ("internal_error" to "Internal server error."))
    val (code,message) = messages.getValue(status)
    return response(ExactJson.obj("error" to ExactJson.obj("code" to ExactJson.text(code), "message" to ExactJson.text(message))),
        status, retry?.let { mapOf("Retry-After" to listOf(it)) } ?: emptyMap())
}
internal class MemoryBlob : DurableBlob {
    var bytes: ByteArray? = null
    var failBefore = false
    var failAfter = false
    var hook: (() -> Unit)? = null
    @Synchronized override fun <T> locked(block: () -> T) = block()
    override fun read() = bytes?.clone()
    override fun replace(bytes: ByteArray) {
        hook?.invoke()
        if (failBefore) throw StorageFailure()
        this.bytes = bytes.clone()
        if (failAfter) throw StorageFailure()
    }
}
internal class TestCipher : CredentialCipher {
    var lost = false
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    override fun seal(plaintext: ByteArray): ByteArray {
        if (lost) throw StorageFailure()
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        return iv + Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)); doFinal(plaintext)
        }
    }
    override fun open(ciphertext: ByteArray): ByteArray {
        if (lost) throw StorageFailure()
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, ciphertext.copyOfRange(0,12)))
            doFinal(ciphertext.copyOfRange(12,ciphertext.size))
        }
    }
}
internal val origin = ServerOrigin.parse("https://example.test")
internal const val deployment = "00000000-0000-4000-8000-000000000010"
internal const val generation = "00000000-0000-4000-8000-000000000011"
internal const val deviceA = "00000000-0000-4000-8000-000000000012"
internal const val deviceB = "00000000-0000-4000-8000-000000000013"
internal val input = LoginInput("Example", "synthetic-password", "Test phone")
internal class SyntheticServer : ServerTransport {
    val calls = java.util.Collections.synchronizedList(mutableListOf<ServerRequest>())
    var generationValue = generation
    var capabilityValue = fixture("capabilities-response.json")
    var hook: ((ServerRequest) -> ServerResponse?)? = null
    override fun execute(request: ServerRequest): ServerResponse {
        calls += request
        hook?.invoke(request)?.let { return it }
        return when (request.path) {
            "/api/v1/dataset" -> response(ExactJson.obj("deployment_id" to ExactJson.text(deployment), "generation" to ExactJson.text(generationValue)))
            "/api/v1/capabilities" -> response(capabilityValue)
            "/api/v1/login", "/api/v1/register" -> response(ExactJson.obj("token" to ExactJson.text("a".repeat(64)),
                "user_id" to ExactJson.text("opaque-account-A"), "device_id" to ExactJson.text(deviceA),
                "session_kind" to ExactJson.text("app"), "expires_at" to JsonValue.Null))
            "/api/v1/me" -> response(ExactJson.obj("id" to ExactJson.text("opaque-account-A"), "device_id" to ExactJson.text(deviceA),
                "username" to ExactJson.text("Example"), "role" to ExactJson.text("user")))
            "/api/v1/devices" -> response(JsonValue.Arr(emptyList()))
            "/api/v1/logout" -> response(ExactJson.obj("status" to ExactJson.text("revoked")))
            else -> throw AssertionError("Unexpected synthetic endpoint")
        }
    }
}
internal inline fun <reified T:Throwable> rejected(block:()->Unit): T {
    try { block() } catch(e:Throwable) { if(e is T)return e;throw e }
    throw AssertionError("Expected rejection: " + T::class.java.simpleName)
}
