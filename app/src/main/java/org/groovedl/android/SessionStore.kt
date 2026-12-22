package org.groovedl.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.groovedl.server.PrivateAtomicBlob
import org.groovedl.server.ExactJson
import org.groovedl.server.JsonValue
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SessionStore(context: Context) {
    private class Shared {val generation=AtomicInteger(0)}
    companion object {private val shared=ConcurrentHashMap<String,Shared>();private val leases=ThreadLocal.withInitial{mutableMapOf<String,String>()}}
    private val path=File(context.noBackupFilesDir,"provider-account-fence-v1").absolutePath
    private val state=shared.getOrPut(path){Shared()}
    private val fence=PrivateAtomicBlob(File(path))
    private val prefs = context.getSharedPreferences("private_account", Context.MODE_PRIVATE)
    val generation=state.generation
    private fun digest(value:String?)=MessageDigest.getInstance("SHA-256").digest((value?:"").toByteArray()).joinToString(""){"%02x".format(it)}
    private fun header():Map<String,JsonValue>?=fence.read()?.let{(ExactJson.parse(it) as? JsonValue.Obj)?.fields?:throw UserError("Provider identity fence is unreadable.")}
    private fun stamp(epoch:String,sealed:String?,pending:Boolean) {
        fence.replace(ExactJson.encode(ExactJson.obj("epoch" to JsonValue.Str(epoch),"sealed_hash" to JsonValue.Str(digest(sealed)),"pending" to JsonValue.Bool(pending))).toByteArray())
    }
    private fun verifyHeader():String {
        val sealed=prefs.getString("sealed",null);val h=header()
        if(h==null){val epoch=UUID.randomUUID().toString();stamp(epoch,sealed,false);return epoch}
        val epoch=(h["epoch"] as? JsonValue.Str)?.value?:throw UserError("Provider identity needs recovery.")
        if(h["pending"]!=JsonValue.Bool(false)||h["sealed_hash"]!=JsonValue.Str(digest(sealed)))throw UserError("Provider account changed or its save was interrupted. Reopen and explicitly review the provider account.")
        return epoch
    }
    /** Shared owner -> file lock. Never acquire this owner from C/vault callbacks. No provider I/O under lease. */
    fun <T> withCatalogueLease(block:()->T):T=synchronized(state) {
        val held=leases.get()!!
        if(path in held)return@synchronized block()
        fence.locked {val epoch=verifyHeader();held[path]=epoch;try{block()}finally{held.remove(path)}}
    }
    fun catalogueEpoch():String=withCatalogueLease{leases.get()!!.getValue(path)}
    private fun <T> mutation(recovery:Boolean=false,block:(String)->T):T=synchronized(state) {
        if(path in leases.get()!!)throw UserError("Provider account cannot change inside a catalogue review lease.")
        fence.locked{block(if(recovery)UUID.randomUUID().toString()else verifyHeader())}
    }
    private fun saveSealed(data:String?,epoch:String) {
        // Pre-commit durable intent; any interrupted two-file save freezes D, never trusts stale credentials.
        stamp(epoch,data,true)
        val edit=prefs.edit();if(data==null)edit.remove("sealed")else edit.putString("sealed",data)
        if(!edit.commit())throw UserError("Could not save the account on this device.")
        stamp(epoch,data,false)
    }
    private val alias = "groovedl.account.v1"
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun get(): Profile? = synchronized(state) {
        val saved = prefs.getString("sealed", null) ?: return@synchronized null
        try {
            val pieces = saved.split(':'); val iv = Base64.decode(pieces[0], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
            Profile.parse(JSONObject(String(cipher.doFinal(Base64.decode(pieces[1], Base64.NO_WRAP)), Charsets.UTF_8)))
        } catch (_: Exception) { throw UserError("The saved account could not be read. Import your private setup again.") }
    }
    private fun write(profile: Profile,epoch:String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(profile.json().toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        saveSealed(data,epoch)
    }
    fun replace(profile: Profile, expected: Int = generation.get()) = mutation { if(expected != generation.get()) throw UserError("The account changed. Please retry."); write(profile,UUID.randomUUID().toString());generation.incrementAndGet();Unit }
    fun rotate(old: String, token: String) = mutation { epoch ->
        val p = get() ?: throw UserError("Sign in again.")
        if (p.token != old) throw UserError("The account changed. Please retry.")
        write(p.copy(token = token),epoch)
    }
    fun quality(value: String) = mutation { epoch -> val p = get() ?: throw UserError("Import your account first."); write(p.copy(quality = value),epoch) }
    fun clear() = mutation(recovery=true) { saveSealed(null,UUID.randomUUID().toString());generation.incrementAndGet();Unit }
}
