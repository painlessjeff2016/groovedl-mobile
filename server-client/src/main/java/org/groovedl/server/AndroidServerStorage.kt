package org.groovedl.server

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** No provider alias, SharedPreferences, filesDir or music-store access. */
class AndroidServerStorage(context: Context) {
    private val root = File(context.noBackupFilesDir, "groovedl-server-v1")
    val vault: CredentialVault = AtomicCredentialVault(PrivateAtomicBlob(File(root, "credentials.json")), AndroidCredentialCipher())
    fun installationId(): String = InstallationIdentity(PrivateAtomicBlob(File(root, "installation"))).get()
}

/** Separate from both the credential key and the credential record. Never regenerated on read failure. */
class InstallationIdentity(private val blob: DurableBlob) {
    fun get(): String = try {
        blob.locked {
            val old = blob.read()
            if (old != null) uuid4(old.toString(Charsets.US_ASCII))
            else UUID.randomUUID().toString().also { blob.replace(it.toByteArray(Charsets.US_ASCII)) }
        }
    } catch (_: Exception) { throw StorageFailure() }
}

/** Write failures (including directory fsync) are reported even if rename already happened. */
class PrivateAtomicBlob(private val file: File) : DurableBlob {
    companion object {
        private val locks = ConcurrentHashMap<String, Any>()
    }
    override fun <T> locked(block: () -> T): T = synchronized(locks.getOrPut(file.absolutePath) { Any() }) {
        val directory = file.parentFile ?: throw StorageFailure()
        if (!directory.exists()) {
            if (!directory.mkdirs() && !directory.isDirectory) throw StorageFailure()
            Os.chmod(directory.absolutePath, 448) // 0700
            syncDirectory(directory.parentFile ?: throw StorageFailure())
        }
        RandomAccessFile(File(directory, file.name + ".lock"), "rw").use { lockFile ->
            lockFile.channel.lock().use { block() }
        }
    }
    override fun read(): ByteArray? {
        if (!file.exists()) return null
        if (file.length() > 1024 * 1024) throw StorageFailure()
        return file.readBytes()
    }
    override fun replace(bytes: ByteArray) {
        val directory = file.parentFile ?: throw StorageFailure()
        val temp = File(directory, "." + file.name + "." + UUID.randomUUID() + ".tmp")
        try {
            FileChannel.open(temp.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { channel ->
                Os.chmod(temp.absolutePath, 384) // 0600
                val buffer = java.nio.ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(directory)
        } finally { if (temp.exists()) temp.delete() }
    }
    private fun syncDirectory(directory: File) {
        if (!directory.isDirectory) throw StorageFailure()
        val fd = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }
}

class AndroidCredentialCipher internal constructor(private val alias: String) : CredentialCipher {
    companion object { private const val ALIAS = "groovedl.server.credential.v1" }
    constructor() : this(ALIAS)
    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) throw StorageFailure()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    override fun seal(plaintext: ByteArray): ByteArray = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(true)) }
        cipher.iv + cipher.doFinal(plaintext)
    } catch (_: Exception) { throw StorageFailure() }
    override fun open(ciphertext: ByteArray): ByteArray = try {
        if (ciphertext.size < 28) throw StorageFailure()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, ciphertext.copyOfRange(0, 12)))
        }
        cipher.doFinal(ciphertext.copyOfRange(12, ciphertext.size))
    } catch (_: Exception) { throw StorageFailure() }
}
