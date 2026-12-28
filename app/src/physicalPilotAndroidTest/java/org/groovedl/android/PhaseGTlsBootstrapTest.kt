package org.groovedl.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PhaseGTlsBootstrapTest {
    @Test fun bootstrapStartsWithoutMusicOrCredentialStores() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        require(context.packageName=="org.groovedl.android.physicalpilot")
        val app=context.applicationContext as GrooveApplication
        require(runCatching{app.library}.exceptionOrNull() is UninitializedPropertyAccessException)
        require(runCatching{app.account}.exceptionOrNull() is UninitializedPropertyAccessException)
        require(runCatching{app.playback}.exceptionOrNull() is UninitializedPropertyAccessException)
        require(context.databaseList().isEmpty())
    }
    @Test fun credentialFreeDefaultTrustProbe() {
        bootstrapStartsWithoutMusicOrCredentialStores()
        val inst=InstrumentationRegistry.getInstrumentation()
        require(inst.targetContext.packageName=="org.groovedl.android.physicalpilot")
        require(inst.context.packageName=="org.groovedl.android.physicalpilot.test")
        require(InstrumentationRegistry.getArguments().getString("phaseGTlsBootstrap")=="confirmed")
        val root=File(inst.targetContext.noBackupFilesDir,"phase-g")
        val out=File(root,"tls-bootstrap-receipt.json")
        require(!out.exists()) // A previous attempt requires a new reviewed plan; never overwrite evidence.
        val cfg=JSONObject(File(root,"tls-bootstrap.json").readText())
        PhaseGTlsBootstrap.validate(cfg)
        require(cfg.getInt("user")==android.os.Process.myUid()/100000)
        val receipt=PhaseGTlsBootstrap.probe(cfg)
        bootstrapStartsWithoutMusicOrCredentialStores()
        out.outputStream().use{stream->stream.write(receipt.toString().toByteArray());stream.fd.sync()}
    }
}
