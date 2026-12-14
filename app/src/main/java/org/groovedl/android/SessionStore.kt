package org.groovedl.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("private_account", Context.MODE_PRIVATE)
    val generation = AtomicInteger(0)
    private val alias = "groovedl.account.v1"
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    @Synchronized fun get(): Profile? {
        val saved = prefs.getString("sealed", null) ?: return null
        try {
            val pieces = saved.split(':'); val iv = Base64.decode(pieces[0], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
            return Profile.parse(JSONObject(String(cipher.doFinal(Base64.decode(pieces[1], Base64.NO_WRAP)), Charsets.UTF_8)))
        } catch (_: Exception) { throw UserError("The saved account could not be read. Import your private setup again.") }
    }
    @Synchronized private fun write(profile: Profile) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(profile.json().toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        if (!prefs.edit().putString("sealed", data).commit()) throw UserError("Could not save the account on this device.")
    }
    @Synchronized fun replace(profile: Profile, expected: Int = generation.get()) { if(expected != generation.get()) throw UserError("The account changed. Please retry."); write(profile); generation.incrementAndGet() }
    @Synchronized fun rotate(old: String, token: String) {
        val p = get() ?: throw UserError("Sign in again.")
        if (p.token != old) throw UserError("The account changed. Please retry.")
        write(p.copy(token = token))
    }
    @Synchronized fun quality(value: String) { val p = get() ?: throw UserError("Import your account first."); write(p.copy(quality = value)) }
    @Synchronized fun clear() { prefs.edit().clear().commit(); generation.incrementAndGet() }
}
