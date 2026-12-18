package org.groovedl.server

import java.util.Base64
import java.util.UUID

class StorageFailure : Exception("Server credential storage is unavailable; activation remains frozen.")
data class PartitionKey(val origin: ServerOrigin, val deployment: String, val account: String, val generation: String) {
    internal fun json() = ExactJson.obj("origin" to ExactJson.text(origin.value), "deployment" to ExactJson.text(deployment),
        "account" to ExactJson.text(account), "generation" to ExactJson.text(generation))
    companion object {
        internal fun parse(v: JsonValue): PartitionKey {
            val o = v.objectFields()
            return PartitionKey(ServerOrigin.parse(o.string("origin")), uuid4(o.string("deployment")),
                opaque(o.string("account")), uuid4(o.string("generation")))
        }
    }
}
data class ServerIdentity(val partition: PartitionKey, val device: String) {
    internal fun json() = ExactJson.obj("partition" to partition.json(), "device" to ExactJson.text(device))
    companion object {
        internal fun parse(v: JsonValue): ServerIdentity {
            val o = v.objectFields()
            return ServerIdentity(PartitionKey.parse(o.required("partition")), opaque(o.string("device")))
        }
    }
}
class ServerCredential(val identity: ServerIdentity, internal val token: BearerToken) {
    override fun toString() = "[stored server credential]"
    internal fun json() = ExactJson.obj("identity" to identity.json(), "token" to ExactJson.text(token.value))
}
data class VaultHeader(val revision: Long, val enabled: Boolean, val owners: Set<PartitionKey>, val cooldowns: Map<ServerOrigin, Long>,
                       val lastOperation: String? = null)

/** Implementations must serialize read/CAS across all instances sharing a backing file. */
interface CredentialVault {
    /** Hold the backing-store lock through a final resource commit. Unsupported stores fail closed. */
    fun <T> withRevision(expectedRevision:Long, block:()->T):T = throw StorageFailure()
    fun header(): VaultHeader
    fun credential(): ServerCredential?
    fun save(expectedRevision: Long, credential: ServerCredential?, operation: String = UUID.randomUUID().toString()): Boolean
    fun cooldown(expectedRevision: Long, origin: ServerOrigin, seconds: Long, operation: String = UUID.randomUUID().toString()): Boolean
}
interface DurableBlob {
    fun <T> locked(block: () -> T): T
    fun read(): ByteArray?
    /** Must fsync contents and directory and atomically replace, or report failure. */
    fun replace(bytes: ByteArray)
}
interface CredentialCipher {
    fun seal(plaintext: ByteArray): ByteArray
    fun open(ciphertext: ByteArray): ByteArray
}

/** Disabled state is readable/writable without the encryption key, including after key loss. */
class AtomicCredentialVault(private val blob: DurableBlob, private val cipher: CredentialCipher) : CredentialVault {
    private data class Record(val header: VaultHeader, val sealed: ByteArray?)
    private fun read(): Record {
        val bytes = blob.read() ?: return Record(VaultHeader(0, false, emptySet(), emptyMap()), null)
        if (bytes.size > 1024 * 1024) throw StorageFailure()
        val o = ExactJson.parse(bytes).objectFields()
        if (o.long("version") != 1L) throw StorageFailure()
        val owners = (o.required("owners") as? JsonValue.Arr)?.items?.map(PartitionKey::parse)?.toSet() ?: throw StorageFailure()
        val cooldowns = o.required("cooldowns").objectFields().map { ServerOrigin.parse(it.key) to ExactJson.int64(it.value) }.toMap()
        val enabled = o.bool("enabled")
        val sealed = if (o.required("sealed") === JsonValue.Null) null else Base64.getDecoder().decode(o.string("sealed"))
        if (enabled != (sealed != null)) throw StorageFailure()
        val operation = if (o.required("last_operation") === JsonValue.Null) null else uuid4(o.string("last_operation"))
        return Record(VaultHeader(o.long("revision"), enabled, owners, cooldowns, operation), sealed)
    }
    private fun write(r: Record) {
        val h = r.header
        val value = ExactJson.obj("version" to JsonValue.Num("1"), "revision" to JsonValue.Num(h.revision.toString()),
            "enabled" to JsonValue.Bool(h.enabled), "owners" to JsonValue.Arr(h.owners.map { it.json() }),
            "last_operation" to (h.lastOperation?.let(ExactJson::text) ?: JsonValue.Null),
            "cooldowns" to JsonValue.Obj(h.cooldowns.mapKeys { it.key.value }.mapValues { JsonValue.Num(it.value.toString()) }),
            "sealed" to (r.sealed?.let { ExactJson.text(Base64.getEncoder().encodeToString(it)) } ?: JsonValue.Null))
        val bytes = ExactJson.encode(value).toByteArray(Charsets.UTF_8)
        if (bytes.size > 1024 * 1024) throw StorageFailure()
        blob.replace(bytes)
    }
    private fun <T> safely(action: () -> T): T = try { blob.locked(action) } catch (_: Exception) { throw StorageFailure() }
    override fun <T> withRevision(expectedRevision:Long, block:()->T):T {
        var callback=false
        try {return blob.locked {
            val h=try{read().header}catch(_:Exception){throw StorageFailure()}
            if(!h.enabled||h.revision!=expectedRevision)throw StaleSession()
            callback=true;block() // Never reacquire this non-reentrant backing-file lock.
        }}catch(e:Exception){
            if(callback||e is StaleSession||e is StorageFailure)throw e
            throw StorageFailure()
        }
    }
    override fun header() = safely { read().header }
    override fun credential(): ServerCredential? = safely {
        val record = read()
        record.sealed?.let {
            val plain = cipher.open(it)
            try {
                val o = ExactJson.parse(plain).objectFields()
                val c = ServerCredential(ServerIdentity.parse(o.required("identity")), BearerToken.parse(o.string("token")))
                if (c.identity.partition !in record.header.owners) throw StorageFailure()
                c
            } finally { plain.fill(0) }
        }
    }
    override fun save(expectedRevision: Long, credential: ServerCredential?, operation: String): Boolean = safely {
        uuid4(operation)
        val old = read()
        if (old.header.revision != expectedRevision) false
        else {
            if (expectedRevision == Long.MAX_VALUE) throw StorageFailure()
            val sealed = credential?.let {
                val bytes = ExactJson.encode(it.json()).toByteArray(Charsets.UTF_8)
                try { cipher.seal(bytes) } finally { bytes.fill(0) }
            }
            val owners = old.header.owners + listOfNotNull(credential?.identity?.partition)
            write(Record(VaultHeader(expectedRevision + 1, credential != null, owners, old.header.cooldowns, operation), sealed))
            true
        }
    }
    override fun cooldown(expectedRevision: Long, origin: ServerOrigin, seconds: Long, operation: String): Boolean = safely {
        uuid4(operation)
        require(seconds == 0L || seconds >= 300)
        val old = read()
        if (old.header.revision != expectedRevision) false
        else {
            if (expectedRevision == Long.MAX_VALUE) throw StorageFailure()
            val cooldowns = if (seconds == 0L) old.header.cooldowns - origin else
                old.header.cooldowns + (origin to maxOf(seconds, old.header.cooldowns[origin] ?: 0))
            write(Record(old.header.copy(revision = expectedRevision + 1, cooldowns = cooldowns, lastOperation = operation), old.sealed))
            true
        }
    }
}
