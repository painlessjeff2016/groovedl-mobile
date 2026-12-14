package org.groovedl.android

import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Run seed → force-stop → verify → clear → force-stop → empty, on the isolated emulator only. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaybackRestartProbe {
    private fun descendants(view:View):List<View> = listOf(view)+(if(view is ViewGroup)(0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }else emptyList())
    private fun awaitState(condition:()->Boolean) {
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10)
        while(!condition()&&System.nanoTime()<deadline)Thread.sleep(20)
        assertTrue("The service did not checkpoint its confirmed player state",condition())
    }
    @Test fun checkpointAcrossRealProcessDeath() {
        val stage=InstrumentationRegistry.getArguments().getString("playback_stage")
        assumeTrue(stage in listOf("seed","verify","clear","empty"))
        assumeTrue(Build.MODEL.contains("sdk",true)||Build.FINGERPRINT.contains("generic"))
        val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext;val app=context.applicationContext as GrooveApplication
        app.updates.automatic=false
        lateinit var future:com.google.common.util.concurrent.ListenableFuture<MediaBrowser>
        inst.runOnMainSync { future=MediaBrowser.Builder(context,SessionToken(context,ComponentName(context,PlaybackService::class.java))).buildAsync() }
        val browser=future.get(10,TimeUnit.SECONDS)
        try {
            when(stage) {
                "seed" -> {
                    val a=Row("track","restart-a","Restart fixture A","Fixture artist","Fixture album",duration=180000)
                    val b=Row("track","restart-b","Restart fixture B","Fixture artist","Fixture album",duration=180000)
                    app.library.save("queue",listOf(b)) // Stale upgrade data must not override a later clear.
                    app.api.rows[a.key]=a;app.api.rows[b.key]=b
                    val ready=CountDownLatch(1)
                    inst.runOnMainSync {
                        browser.addListener(object:Player.Listener { override fun onEvents(player:Player,events:Player.Events) {
                            if(player.mediaItemCount==3&&player.currentMediaItemIndex==2&&player.currentPosition==23456L)ready.countDown()
                        } })
                        browser.setMediaItems(listOf(a,b,a).map { RadioExtras.attach(it.mediaItem(),RadioSeed.song(a)) },2,23456)
                        browser.shuffleModeEnabled=true;browser.repeatMode=Player.REPEAT_MODE_ALL
                    }
                    assertTrue(ready.await(10,TimeUnit.SECONDS));inst.waitForIdleSync()
                    // Controller callbacks can reflect optimistic local state before the service
                    // has resolved onAddMediaItems and applied the actual queue.
                    awaitState { app.playback.latest.entries.size==3&&app.playback.latest.index==2&&app.playback.latest.positionMs==23456L&&app.playback.latest.shuffle&&app.playback.latest.repeat==Player.REPEAT_MODE_ALL }
                    app.playback.flush().get(10,TimeUnit.SECONDS)
                    assertEquals(2,app.playback.latest.index);assertEquals(23456L,app.playback.latest.positionMs)
                    context.getSharedPreferences("restart_probe",0).edit().putString("expected",app.playback.latest.json().toString()).commit()
                }
                "verify" -> {
                    val expected=PlaybackSnapshot.parse(org.json.JSONObject(context.getSharedPreferences("restart_probe",0).getString("expected",null)!!))
                    assertEquals(expected,app.playback.latest)
                    inst.runOnMainSync {
                        assertEquals(expected.entries.map { it.track.key },(0 until browser.mediaItemCount).map { browser.getMediaItemAt(it).mediaId })
                        assertEquals(2,browser.currentMediaItemIndex);assertEquals(23456L,browser.currentPosition)
                        assertTrue(browser.shuffleModeEnabled);assertEquals(Player.REPEAT_MODE_ALL,browser.repeatMode)
                        assertFalse(browser.playWhenReady);assertEquals(Player.STATE_IDLE,browser.playbackState)
                        assertEquals(expected.entries[2].radio,RadioExtras.seed(browser.currentMediaItem))
                        val order=ArrayList<Int>();val timeline=browser.currentTimeline;var i=timeline.getFirstWindowIndex(true)
                        while(i!=androidx.media3.common.C.INDEX_UNSET&&order.size<browser.mediaItemCount){order.add(i);i=timeline.getNextWindowIndex(i,Player.REPEAT_MODE_OFF,true)}
                        assertEquals(expected.order,order)
                    }
                    val activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
                    try {
                        inst.waitForIdleSync()
                        inst.runOnMainSync {
                            descendants(activity.window.decorView).first { it.contentDescription=="Open Now Playing" }.performClick()
                            assertEquals("Restart fixture A",activity.findViewById<TextView>(R.id.now_playing_title).text.toString())
                        }
                    }finally { inst.runOnMainSync { activity.finish() } }
                }
                "clear" -> {
                    inst.runOnMainSync { browser.clearMediaItems() };inst.waitForIdleSync();awaitState { app.playback.latest.entries.isEmpty() };app.playback.flush().get(10,TimeUnit.SECONDS)
                    assertTrue(app.playback.latest.entries.isEmpty())
                }
                "empty" -> {
                    assertTrue(app.playback.latest.entries.isEmpty());assertTrue(app.library.list("queue").isNotEmpty())
                    inst.runOnMainSync { assertEquals(0,browser.mediaItemCount) }
                }
            }
        }finally { inst.runOnMainSync { browser.release() };inst.waitForIdleSync();app.playback.flush().get(10,TimeUnit.SECONDS) }
    }
}
