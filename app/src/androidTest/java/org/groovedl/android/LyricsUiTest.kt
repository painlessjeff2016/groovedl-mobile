package org.groovedl.android

import android.content.Intent
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsUiTest {
    private fun descendants(view:View):List<View> = listOf(view)+(if(view is ViewGroup)(0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }else emptyList())
    @Test fun nowPlayingLyricsButtonOpensAnIndependentDismissibleView() {
        assumeTrue(Build.MODEL.contains("sdk",true)||Build.FINGERPRINT.contains("generic"))
        val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext;val app=context.applicationContext as GrooveApplication
        val automatic=app.updates.automatic;app.updates.automatic=false
        val activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        try {
            inst.runOnMainSync {
                val trigger=descendants(activity.window.decorView).first { it.contentDescription=="Show lyrics" }
                trigger.performClick()
            }
            inst.waitForIdleSync()
            val field=MainActivity::class.java.getDeclaredField("lyricsDialog").apply { isAccessible=true }
            val dialog=field.get(activity) as LyricsDialog
            inst.runOnMainSync {
                assertTrue(dialog.isShowing)
                assertTrue(descendants(dialog.window!!.decorView).filterIsInstance<TextView>().any { it.text.toString()=="Choose a song to see its lyrics." })
                descendants(dialog.window!!.decorView).filterIsInstance<TextView>().first { it.text.toString()=="Close" }.performClick()
                assertFalse(dialog.isShowing)
            }
        } finally { inst.runOnMainSync { activity.finish() };app.updates.automatic=automatic }
    }
}
