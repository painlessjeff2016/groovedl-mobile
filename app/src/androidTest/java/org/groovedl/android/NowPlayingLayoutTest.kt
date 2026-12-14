package org.groovedl.android

import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@UnstableApi
@RunWith(AndroidJUnit4::class)
class NowPlayingLayoutTest {
    private fun descendants(view:View):List<View> = listOf(view)+(if(view is ViewGroup)(0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }else emptyList())
    @Test fun longMetadataNeverCreatesAScrollerAndControlsFitPhoneAndLandscape() {
        // This UI fixture intentionally changes a queue; never run it on a real handset.
        assumeTrue(Build.MODEL.contains("sdk",true)||Build.FINGERPRINT.contains("generic"))
        val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext
        val app=context.applicationContext as GrooveApplication
        val row=Row("track","layout-fixture",("An exceptionally long song title with several chapters and an extended subtitle ").repeat(7),
            "An artist with a very long collaborative credit ".repeat(5),"An album with a very long name ".repeat(5))
        app.api.rows[row.key]=row
        val activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        lateinit var future:com.google.common.util.concurrent.ListenableFuture<MediaController>
        inst.runOnMainSync { future=MediaController.Builder(context,SessionToken(context,ComponentName(context,PlaybackService::class.java))).buildAsync() }
        val controller=future.get(10,TimeUnit.SECONDS)
        try {
            val metadata=CountDownLatch(1)
            inst.runOnMainSync {
                controller.addListener(object:Player.Listener { override fun onEvents(player:Player,events:Player.Events) { if(player.currentMediaItem?.mediaId==row.key)metadata.countDown() } })
                controller.setMediaItem(row.mediaItem())
            }
            assertTrue(metadata.await(10,TimeUnit.SECONDS));inst.waitForIdleSync()
            inst.runOnMainSync {
                descendants(activity.window.decorView).first { it.contentDescription=="Open Now Playing" }.performClick()
            }
            Thread.sleep(250);inst.waitForIdleSync()
            inst.runOnMainSync {
                val viewport=activity.findViewById<NowPlayingViewport>(R.id.now_playing_viewport)
                assertFalse(descendants(viewport).any { it is ScrollView })
                assertFalse(descendants(viewport).any { it.contentDescription=="Show playing queue" })
                val shuffle=descendants(viewport).first { it.contentDescription?.toString()?.startsWith("Shuffle")==true }
                val repeat=descendants(viewport).first { it.contentDescription?.toString()?.startsWith("Repeat")==true }
                val play=descendants(viewport).first { it.contentDescription=="Play" }
                assertSame(shuffle.parent,play.parent);assertSame(repeat.parent,play.parent)
                val density=context.resources.displayMetrics.density
                for((w,h)in listOf(411 to 800,320 to 640,900 to 360)) {
                    val width=(w*density).toInt();val height=(h*density).toInt()
                    viewport.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
                    viewport.layout(0,0,width,height)
                    val title=activity.findViewById<TextView>(R.id.now_playing_title)
                    assertEquals(row.title,title.text.toString())
                    assertTrue(title.ellipsize==null||title.ellipsize==android.text.TextUtils.TruncateAt.MARQUEE)
                    assertEquals(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,26f,context.resources.displayMetrics),title.textSize,.1f)
                    for(child in descendants(viewport).filter { it.isClickable&&it.visibility==View.VISIBLE }) {
                        var current:View=child;var x=0;var y=0;var hidden=false
                        while(current!==viewport) {
                            hidden=hidden||current.visibility!=View.VISIBLE
                            x+=current.left;y+=current.top
                            current=current.parent as View
                        }
                        if(!hidden) {
                            assertTrue("Control extends horizontally: ${child.contentDescription}",x>=0&&x+child.width<=width)
                            assertTrue("Control extends vertically at $w x $h: ${child.contentDescription}",y>=0&&y+child.height<=height)
                        }
                    }
                }
                // A tall phone should spend spare height between groups, not below them.
                val width=(411*density).toInt();val height=(840*density).toInt()
                viewport.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
                viewport.layout(0,0,width,height)
                val groups=play.parent.parent as ViewGroup
                val quality=descendants(viewport).first { it.contentDescription=="Current stream quality. Tap for details." }
                val gap=(quality.layoutParams as android.widget.LinearLayout.LayoutParams).topMargin
                assertTrue("Tall phones should have breathing room between groups",gap>=(8*density).toInt())
                assertTrue("Transport should use available width",shuffle.left==0&&repeat.right==groups.width)
            }
        } finally { inst.runOnMainSync { controller.clearMediaItems();controller.release();activity.finish() } }
    }
}
