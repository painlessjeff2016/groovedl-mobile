package org.groovedl.android

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Fixture APKs are generated locally with a higher code, plus a differently signed copy. */
@RunWith(AndroidJUnit4::class)
class AppUpdatesArchiveTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun fixture(name:String):File {
        assumeTrue(Build.MODEL.contains("sdk",true)||Build.FINGERPRINT.contains("generic"))
        val file=File(context.cacheDir,"update-fixtures/$name")
        assumeTrue("Provide local APK fixtures to run archive verification",file.isFile)
        return file
    }
    private fun update()=AppUpdate(AppUpdates(context).currentCode()+1,"0.1.0-update-fixture","https://github.com/${AppUpdate.REPOSITORY}/releases/download/fixture/app.apk","00".repeat(32),1,true,"")
    @Test fun higherVersionWithTheSameKeyIsAccepted() {
        AppUpdates(context).validateArchive(fixture("future.apk"),update())
    }
    @Test fun higherVersionWithADifferentKeyIsRejected() {
        try { AppUpdates(context).validateArchive(fixture("different-key.apk"),update());fail("Different signing key accepted") }
        catch(e:UserError){assertTrue(e.message!!.contains("signing key"))}
    }
    @Test fun installedVersionCannotBePresentedAsAnUpdate() {
        assumeTrue(Build.MODEL.contains("sdk",true)||Build.FINGERPRINT.contains("generic"))
        val manager=AppUpdates(context)
        try { manager.validateArchive(File(context.applicationInfo.sourceDir),update().copy(code=manager.currentCode(),version=manager.currentVersion()));fail("Same version accepted") }
        catch(e:UserError){assertTrue(e.message!!.contains("newer version"))}
    }
}
