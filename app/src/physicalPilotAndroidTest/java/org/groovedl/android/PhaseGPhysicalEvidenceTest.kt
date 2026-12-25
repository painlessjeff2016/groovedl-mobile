package org.groovedl.android

import android.os.Build
import android.security.keystore.KeyInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/** Observes only this isolated package's existing key; never generates/deletes/invalidates a key. */
@RunWith(AndroidJUnit4::class)
class PhaseGPhysicalEvidenceTest {
    @Test fun collectSanitizedExistingKeystoreObservation(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        require(context.packageName=="org.groovedl.android.physicalpilot")
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val key=store.getKey("groovedl.server.credential.v1",null) as? SecretKey
        val level=if(key==null)"NOT_RUN_NO_CREDENTIAL_KEY"else{
            val info=SecretKeyFactory.getInstance(key.algorithm,"AndroidKeyStore").getKeySpec(key,KeyInfo::class.java) as KeyInfo
            if(Build.VERSION.SDK_INT>=31)"security_level_${info.securityLevel}"else if(info.isInsideSecureHardware)"hardware_backed_legacy_api"else"software_legacy_api"
        }
        val record=JSONObject().put("schema",1).put("sdk",Build.VERSION.SDK_INT).put("security_patch",Build.VERSION.SECURITY_PATCH)
            .put("fingerprint_sha256",MessageDigest.getInstance("SHA-256").digest(Build.FINGERPRINT.toByteArray()).joinToString(""){"%02x".format(it)})
            .put("keystore",level).put("screen_lock","NOT_RUN_MANUAL_CASE").put("key_invalidation","NOT_RUN_MANUAL_CASE").put("power_loss","NOT_RUN_NO_RISKY_POWER_INTERRUPTION").put("synthetic_only",true)
        File(context.noBackupFilesDir,"phase-g/evidence.json").apply{parentFile!!.mkdirs();writeText(record.toString())}
    }
}
