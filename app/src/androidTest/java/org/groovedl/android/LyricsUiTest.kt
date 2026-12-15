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
                descendants(dialog.window!!.decorView).first { it.contentDescription=="Close lyrics" }.performClick()
                assertFalse(dialog.isShowing)
            }
        } finally { inst.runOnMainSync { activity.finish() };app.updates.automatic=automatic }
    }
    @Test fun syncedLyricsUseTheFullWindowAndCustomFollowControls() {
        assumeTrue(Build.MODEL.contains("sdk",true)||Build.FINGERPRINT.contains("generic"))
        val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext;val app=context.applicationContext as GrooveApplication
        val automatic=app.updates.automatic;app.updates.automatic=false
        val activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        try {
            inst.runOnMainSync { descendants(activity.window.decorView).first { it.contentDescription=="Show lyrics" }.performClick() }
            inst.waitForIdleSync()
            val dialog=MainActivity::class.java.getDeclaredField("lyricsDialog").apply { isAccessible=true }.get(activity) as LyricsDialog
            inst.runOnMainSync {
                val lines=listOf("Chasing the daylight", "A little room for music", "Let the city fade away", "Every road has a rhythm", "Every moment has a melody", "And the sound brings us home")
                LyricsDialog::class.java.getDeclaredField("title").apply { isAccessible=true }.let { (it.get(dialog) as TextView).text="Chasing the daylight" }
                LyricsDialog::class.java.getDeclaredField("artist").apply { isAccessible=true }.let { (it.get(dialog) as TextView).apply { text="The Daylight Sessions";visibility=View.VISIBLE } }
                LyricsDialog::class.java.getDeclaredField("cover").apply { isAccessible=true }.let { (it.get(dialog) as android.widget.ImageView).setImageDrawable(context.packageManager.getApplicationIcon(context.packageName)) }
                LyricsDialog::class.java.getDeclaredMethod("render",LyricsDocument::class.java).apply { isAccessible=true }.invoke(dialog,LyricsDocument(lines.mapIndexed { i,line -> LyricLine(i*60000L,line) },"","Fixture source"))
            }
            inst.waitForIdleSync()
            inst.runOnMainSync {
                val views=descendants(dialog.window!!.decorView)
                assertEquals(activity.window.decorView.width,dialog.window!!.decorView.width)
                assertTrue("The new lyrics surface should have no stock grey buttons",views.none { it is android.widget.Button })
                val follow=views.filterIsInstance<TextView>().first { it.text.toString()=="Following lyrics" }
                val scroll=views.filterIsInstance<android.widget.ScrollView>().single()
                val down=android.view.MotionEvent.obtain(0,0,android.view.MotionEvent.ACTION_DOWN,10f,10f,0)
                val up=android.view.MotionEvent.obtain(0,10,android.view.MotionEvent.ACTION_UP,10f,10f,0)
                scroll.dispatchTouchEvent(down);scroll.dispatchTouchEvent(up);down.recycle();up.recycle()
                assertEquals("Follow lyrics",follow.text.toString());follow.performClick();assertEquals("Following lyrics",follow.text.toString())
            }
            if(InstrumentationRegistry.getArguments().getString("visual_capture")=="1") {
                Thread.sleep(400)
                inst.uiAutomation.takeScreenshot().let { bitmap -> java.io.File(context.cacheDir,"lyrics-preview.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) };bitmap.recycle() }
                inst.runOnMainSync {
                    val icon=context.packageManager.getApplicationIcon(context.packageName)
                    val bitmap=android.graphics.Bitmap.createBitmap(432,432,android.graphics.Bitmap.Config.ARGB_8888)
                    icon.setBounds(0,0,432,432);icon.draw(android.graphics.Canvas(bitmap))
                    java.io.File(context.cacheDir,"icon-preview.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) };bitmap.recycle()
                }
            }
            inst.runOnMainSync { dialog.dismiss() }
        }finally { inst.runOnMainSync { activity.finish() };app.updates.automatic=automatic }
    }

}
