package org.groovedl.android

import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.Player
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
import java.util.concurrent.TimeUnit

/** Optional read-only catalogue fixture; credentials are never included in source or test assets. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class CatalogNavigationLiveProbe {
    private fun descendants(view:View):List<View> = listOf(view)+(if(view is ViewGroup)(0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }else emptyList())
    private fun waitUntil(message:String,condition:()->Boolean) {
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(35)
        while(!condition()&&System.nanoTime()<deadline)Thread.sleep(50)
        assertTrue(message,condition())
    }
    @Test fun artistAndAlbumNavigationLeaveTheCurrentQueueAlone() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("live_navigation")=="1")
        assumeTrue(Build.MODEL.contains("sdk",true)||Build.FINGERPRINT.contains("generic"))
        val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext;val app=context.applicationContext as GrooveApplication
        app.updates.automatic=false
        val setup=File(context.cacheDir,"live-private-setup.json");assertTrue(setup.isFile)
        val profile=Profile.parse(JSONObject(setup.readText()));setup.delete();app.api.importProfile(profile)
        val song=app.api.search("Metallica Whiskey In The Jar").first { it.artist=="Metallica" }
        val artists=app.api.relatedArtists(song);assertTrue(artists.isNotEmpty())
        val albums=app.api.relatedAlbums(song);assertTrue(albums.isNotEmpty())
        val album=albums.first();val tracks=app.api.children(album);assertTrue(tracks.isNotEmpty())
        val selected=tracks.firstOrNull { it.id==song.id }?:tracks.first()
        assertEquals(album.id,selected.albumId)
        val releases=app.api.children(artists.first());assertTrue(releases.isNotEmpty());assertTrue(releases.all { it.kind=="album" })
        println("Live relations: ${artists.size} artist(s), ${albums.size} album(s), ${releases.size} releases")
        app.api.rows[selected.key]=selected
        lateinit var future:com.google.common.util.concurrent.ListenableFuture<MediaBrowser>
        inst.runOnMainSync { future=MediaBrowser.Builder(context,SessionToken(context,ComponentName(context,PlaybackService::class.java))).buildAsync() }
        val browser=future.get(10,TimeUnit.SECONDS)
        inst.runOnMainSync { browser.setMediaItem(selected.mediaItem()) }
        waitUntil("Service queue should contain the fixture") { app.playback.latest.entries.singleOrNull()?.track?.key==selected.key }
        val activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        fun parentKind():String? {
            var result:String?=null
            inst.runOnMainSync {
                val page=MainActivity::class.java.getDeclaredField("page").apply { isAccessible=true }.get(activity)
                val parent=page.javaClass.getDeclaredField("parent").apply { isAccessible=true }.get(page) as? Row
                val rows=page.javaClass.getDeclaredField("rows").apply { isAccessible=true }.get(page) as List<*>
                if(rows.isNotEmpty())result=parent?.kind
            }
            return result
        }
        fun expand(){inst.runOnMainSync { descendants(activity.window.decorView).first { it.contentDescription=="Open Now Playing" }.performClick() };inst.waitForIdleSync()}
        try {
            expand()
            inst.runOnMainSync { descendants(activity.window.decorView).first { it.contentDescription=="View artist discography" }.performClick() }
            waitUntil("Tapping the artist should open its release list") { parentKind()=="artist" }
            expand()
            inst.runOnMainSync { descendants(activity.window.decorView).first { it.contentDescription=="Track options" }.performClick() }
            inst.waitForIdleSync()
            waitUntil("The song menu should expose View artist") { inst.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("View artist")?.any { it.text?.toString()=="View artist" }==true }
            val viewAlbum=inst.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("View album").first { it.text?.toString()=="View album" }
            val bounds=android.graphics.Rect();viewAlbum.getBoundsInScreen(bounds)
            val now=android.os.SystemClock.uptimeMillis()
            for(action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
                val event=android.view.MotionEvent.obtain(now,now+10,action,bounds.exactCenterX(),bounds.exactCenterY(),0)
                inst.uiAutomation.injectInputEvent(event,true);event.recycle()
            }
            waitUntil("View album should open the album track list") { parentKind()=="album" }
            expand()
            inst.runOnMainSync { descendants(activity.window.decorView).first { it.contentDescription=="Show lyrics" }.performClick() }
            inst.waitForIdleSync()
            val dialog=MainActivity::class.java.getDeclaredField("lyricsDialog").apply { isAccessible=true }.get(activity) as LyricsDialog
            inst.runOnMainSync { descendants(dialog.window!!.decorView).first { it.contentDescription=="View artist discography" }.performClick() }
            waitUntil("The lyrics artist should open discography too") { parentKind()=="artist" }
            inst.runOnMainSync {
                assertEquals(1,browser.mediaItemCount);assertEquals(selected.key,browser.currentMediaItem?.mediaId)
                assertEquals(Player.STATE_IDLE,browser.playbackState);assertFalse(browser.playWhenReady)
            }
        }finally { inst.runOnMainSync { browser.clearMediaItems();browser.release();activity.finish() } }
    }
}
