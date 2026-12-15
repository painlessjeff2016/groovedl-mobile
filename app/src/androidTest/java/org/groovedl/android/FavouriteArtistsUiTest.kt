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
import java.util.concurrent.TimeUnit

@UnstableApi
@RunWith(AndroidJUnit4::class)
class FavouriteArtistsUiTest {
    private fun descendants(view:View):List<View> = listOf(view)+(if(view is ViewGroup)(0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }else emptyList())
    private fun waitUntil(condition:()->Boolean){val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);while(!condition()&&System.nanoTime()<deadline)Thread.sleep(25);assertTrue(condition())}
    private fun filled(drawable:android.graphics.drawable.Drawable):Boolean {
        val old=android.graphics.Rect(drawable.bounds)
        val bitmap=android.graphics.Bitmap.createBitmap(64,64,android.graphics.Bitmap.Config.ARGB_8888)
        drawable.setBounds(0,0,64,64);drawable.draw(android.graphics.Canvas(bitmap));val filled=android.graphics.Color.alpha(bitmap.getPixel(32,32))>0
        drawable.bounds=old;bitmap.recycle();return filled
    }
    private fun fixtureOnly(){assumeTrue(Build.MODEL.contains("sdk",true)||Build.FINGERPRINT.contains("generic"))}
    @Test fun favouriteArtistAppearsInLibraryAndRemovalRefreshesBackNavigation() {
        fixtureOnly();val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext;val app=context.applicationContext as GrooveApplication
        val automatic=app.updates.automatic;app.updates.automatic=false
        val before=app.library.list("artists");app.library.save("artists",emptyList())
        val artist=Row("artist","ui-artist-fixture","Fixture artist")
        val activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        fun click(value:String){
            var target:View=descendants(activity.window.decorView).filterIsInstance<TextView>().first { it.text.toString()==value }
            while(!target.isClickable)target=target.parent as View
            target.performClick()
        }
        // Supply an already loaded catalogue page; only the remote album request is bypassed.
        fun artistPage(){
            val type=Class.forName("org.groovedl.android.MainActivity\$Page")
            val constructor=type.declaredConstructors.single { it.parameterCount==7 }.apply { isAccessible=true }
            val page=constructor.newInstance(artist.title,emptyList<Row>(),artist,"library",false,null,null)
            MainActivity::class.java.getDeclaredMethod("showPage",type).apply { isAccessible=true }.invoke(activity,page)
        }
        try {
            inst.runOnMainSync {
                artistPage()
                val beforeHeart=descendants(activity.window.decorView).filterIsInstance<TextView>().first { it.text.toString()=="Favourite artist" }
                assertFalse(filled(beforeHeart.compoundDrawablesRelative[0]))
                click("Favourite artist")
                val afterHeart=descendants(activity.window.decorView).filterIsInstance<TextView>().first { it.text.toString()=="Favourited" }
                assertTrue(afterHeart.isSelected);assertTrue(filled(afterHeart.compoundDrawablesRelative[0]))
                assertEquals(listOf(artist),app.library.list("artists"));activity.onBackPressedDispatcher.onBackPressed();click("Favourite artists") }
            inst.runOnMainSync {
                assertTrue(descendants(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString()==artist.title })
                artistPage();click("Favourited");activity.onBackPressedDispatcher.onBackPressed()
                assertTrue(app.library.list("artists").isEmpty())
                assertTrue(descendants(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString()=="Keep your artists close" })
            }
        }finally { inst.runOnMainSync { activity.finish() };app.library.save("artists",before);app.updates.automatic=automatic }
    }
    @Test fun tappingTheMiniPlayerArtistExpandsNowPlayingInsteadOfNavigating() {
        fixtureOnly();val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext;val app=context.applicationContext as GrooveApplication
        val automatic=app.updates.automatic;app.updates.automatic=false
        val beforeFavourites=app.library.list("favorites")
        val row=Row("track","mini-tap-fixture","Fixture song","Fixture artist",duration=120000);app.api.rows[row.key]=row
        lateinit var future:com.google.common.util.concurrent.ListenableFuture<MediaBrowser>
        inst.runOnMainSync { future=MediaBrowser.Builder(context,SessionToken(context,ComponentName(context,PlaybackService::class.java))).buildAsync() }
        val browser=future.get(10,TimeUnit.SECONDS)
        inst.runOnMainSync { browser.setMediaItem(row.mediaItem()) }
        waitUntil { app.playback.latest.entries.singleOrNull()?.track?.key==row.key }
        val activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        try {
            val subtitle=MainActivity::class.java.getDeclaredField("miniSubtitle").apply { isAccessible=true }.get(activity) as TextView
            waitUntil { var ready=false;inst.runOnMainSync { ready=subtitle.text.toString()==row.artist };ready }
            val point=IntArray(2);var x=0f;var y=0f
            inst.runOnMainSync { assertFalse(subtitle.isClickable);subtitle.getLocationOnScreen(point);x=point[0]+subtitle.width/2f;y=point[1]+subtitle.height/2f }
            val now=android.os.SystemClock.uptimeMillis()
            for(action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
                val event=android.view.MotionEvent.obtain(now,now+10,action,x,y,0);inst.uiAutomation.injectInputEvent(event,true);event.recycle()
            }
            waitUntil { var expanded=false;inst.runOnMainSync { expanded=activity.findViewById<View>(R.id.now_playing_viewport).visibility==View.VISIBLE };expanded }
            inst.runOnMainSync {
                assertEquals(row.title,activity.findViewById<TextView>(R.id.now_playing_title).text.toString())
                assertTrue(descendants(activity.findViewById(R.id.now_playing_viewport)).first { it.contentDescription=="View artist discography" }.isClickable)
                val heart=MainActivity::class.java.getDeclaredField("favouriteButton").apply { isAccessible=true }.get(activity) as android.widget.ImageButton
                assertFalse(heart.isSelected);assertFalse(filled(heart.drawable))
                heart.performClick();assertTrue(heart.isSelected);assertTrue(filled(heart.drawable))
                heart.performClick();assertFalse(heart.isSelected);assertFalse(filled(heart.drawable))
                assertEquals(row.key,browser.currentMediaItem?.mediaId);assertEquals(Player.STATE_IDLE,browser.playbackState)
            }
        }finally { inst.runOnMainSync { browser.clearMediaItems();browser.release();activity.finish() };app.library.save("favorites",beforeFavourites);app.updates.automatic=automatic }
    }
    @Test fun albumHeartUpdatesImmediatelyWithoutReopeningThePage() {
        fixtureOnly();val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext;val app=context.applicationContext as GrooveApplication
        val automatic=app.updates.automatic;app.updates.automatic=false
        val before=app.library.list("albums");app.library.save("albums",emptyList())
        val album=Row("album","heart-album-fixture","Fixture album","Fixture artist")
        val track=Row("track","heart-track-fixture","Fixture song","Fixture artist",album.title)
        val activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        try { inst.runOnMainSync {
            val type=Class.forName("org.groovedl.android.MainActivity\$Page")
            val page=type.declaredConstructors.single { it.parameterCount==7 }.apply { isAccessible=true }.newInstance(album.title,listOf(track),album,"library",false,null,null)
            MainActivity::class.java.getDeclaredMethod("showPage",type).apply { isAccessible=true }.invoke(activity,page)
            val heart=descendants(activity.window.decorView).first { it.contentDescription=="Add album" } as android.widget.ImageButton
            assertFalse(heart.isSelected);assertFalse(filled(heart.drawable))
            heart.performClick();assertTrue(heart.isSelected);assertTrue(filled(heart.drawable));assertEquals("Remove album",heart.contentDescription)
            heart.performClick();assertFalse(heart.isSelected);assertFalse(filled(heart.drawable))
        }}finally { inst.runOnMainSync { activity.finish() };app.library.save("albums",before);app.updates.automatic=automatic }
    }

}
