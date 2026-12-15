package org.groovedl.android

import android.content.ComponentName
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@UnstableApi
@RunWith(AndroidJUnit4::class)
class MediaBrowserTest {
    @Test fun carBrowserCanConnectAndBrowseWithoutCredentials() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        lateinit var future: com.google.common.util.concurrent.ListenableFuture<MediaBrowser>
        instrumentation.runOnMainSync {
            future = MediaBrowser.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }
        val browser = future.get(20, TimeUnit.SECONDS)
        try {
            lateinit var root: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.LibraryResult<androidx.media3.common.MediaItem>>
            instrumentation.runOnMainSync { root = browser.getLibraryRoot(null) }
            assertEquals("root", root.get(10, TimeUnit.SECONDS).value!!.mediaId)
            lateinit var children: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.LibraryResult<com.google.common.collect.ImmutableList<androidx.media3.common.MediaItem>>>
            instrumentation.runOnMainSync { children = browser.getChildren("root", 0, 10, null) }
            val folders = children.get(10, TimeUnit.SECONDS).value!!
            assertEquals(listOf("mixes", "playlists", "favorites", "artists", "recent", "albums", "queue"), folders.map { it.mediaId })
            assertTrue(folders.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
            lateinit var mixResult: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.LibraryResult<com.google.common.collect.ImmutableList<androidx.media3.common.MediaItem>>>
            instrumentation.runOnMainSync { mixResult=browser.getChildren("mixes",0,10,null) }
            val mixes=mixResult.get(10,TimeUnit.SECONDS).value!!
            assertTrue(mixes.size<=3)
            for(mix in mixes) {
                assertEquals(true,mix.mediaMetadata.isBrowsable);assertEquals(true,mix.mediaMetadata.isPlayable)
                lateinit var tracksResult: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.LibraryResult<com.google.common.collect.ImmutableList<androidx.media3.common.MediaItem>>>
                instrumentation.runOnMainSync { tracksResult=browser.getChildren(mix.mediaId,0,100,null) }
                val tracks=tracksResult.get(10,TimeUnit.SECONDS).value!!
                assertTrue(tracks.isNotEmpty());assertTrue(tracks.all { it.mediaId.startsWith("track:") })
                if(mix==mixes.first()) {
                    val ready=java.util.concurrent.CountDownLatch(1)
                    instrumentation.runOnMainSync {
                        browser.addListener(object:androidx.media3.common.Player.Listener {
                            override fun onTimelineChanged(timeline:androidx.media3.common.Timeline,reason:Int) {
                                if(browser.mediaItemCount==tracks.size)ready.countDown()
                            }
                        })
                        browser.setMediaItem(mix)
                    }
                    assertTrue("The mix should expand into a canonical track queue",ready.await(10,TimeUnit.SECONDS))
                    instrumentation.runOnMainSync {
                        assertEquals(tracks.map { it.mediaId },(0 until browser.mediaItemCount).map { browser.getMediaItemAt(it).mediaId })
                        browser.clearMediaItems()
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync { browser.release() }
        }
    }
}
