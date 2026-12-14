package org.groovedl.android

import android.content.ComponentName
import android.content.Intent
import android.os.Build
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Optional private local session, never packaged in the APK or run against a physical phone. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaybackLiveProbe {
    @Test fun configuredAccountCanResolveAndPlayATidoTrack() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("live_playback")=="1")
        assumeTrue(Build.MODEL.contains("sdk",true)||Build.FINGERPRINT.contains("generic"))
        val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext;val app=context.applicationContext as GrooveApplication
        val setup=File(context.cacheDir,"live-private-setup.json")
        assertTrue("Private emulator-only account fixture required",setup.isFile)
        val profile=Profile.parse(JSONObject(setup.readText()));setup.delete();app.api.importProfile(profile)
        val query=InstrumentationRegistry.getArguments().getString("live_query")?:"Metallica Whiskey In The Jar"
        val row=app.api.search(query).first()
        // Resolver failure reaches the test directly instead of being hidden by ExoPlayer's wrapper.
        val stream=app.api.stream(row.id);assertTrue(stream.url.startsWith("https://"))
        println("Live resolver succeeded: mime=${stream.mime}; quality=${stream.quality.badge}")
        app.updates.automatic=false
        val activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        lateinit var future:com.google.common.util.concurrent.ListenableFuture<MediaBrowser>
        inst.runOnMainSync { future=MediaBrowser.Builder(context,SessionToken(context,ComponentName(context,PlaybackService::class.java))).buildAsync() }
        val browser=future.get(10,TimeUnit.SECONDS);val ready=CountDownLatch(1);var failure:PlaybackException?=null
        try {
            inst.runOnMainSync {
                browser.addListener(object:Player.Listener {
                    override fun onIsPlayingChanged(isPlaying:Boolean){if(isPlaying)ready.countDown()}
                    override fun onPlayerError(error:PlaybackException){failure=error;ready.countDown()}
                })
                browser.setMediaItem(row.mediaItem());browser.prepare();browser.play()
            }
            val playing=ready.await(45,TimeUnit.SECONDS)
            inst.runOnMainSync { println("Native state: state=${browser.playbackState}, playWhenReady=${browser.playWhenReady}, suppression=${browser.playbackSuppressionReason}, count=${browser.mediaItemCount}, duration=${browser.duration}, error=${browser.playerError?.errorCodeName}") }
            assertTrue("Native playback did not become ready",playing)
            failure?.let { throw AssertionError("Native playback failed: ${it.errorCodeName}") }
            inst.runOnMainSync { assertTrue(browser.isPlaying);assertTrue(browser.duration>0);browser.pause() }
            // Lyrics and playback renewals share a session; check resolving again after lyrics too.
            for(name in listOf("verifiedUntil","accessUntil"))TidoApi::class.java.getDeclaredField(name).apply { isAccessible=true }.setLong(app.api,0)
            val lyricsTask=app.executor.submit<LyricsDocument> { app.api.lyrics(row) }
            val streamTask=app.executor.submit<StreamInfo> { app.api.stream(row.id) }
            val lyrics=lyricsTask.get(45,TimeUnit.SECONDS);streamTask.get(45,TimeUnit.SECONDS)
            println("Concurrent lyrics/stream succeeded; lyrics found: ${lyrics.lines.isNotEmpty()||lyrics.plain.isNotBlank()}")
        }finally { inst.runOnMainSync { browser.stop();browser.clearMediaItems();browser.release();activity.finish() } }
    }
}
