package org.groovedl.android

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SavedPlaylistsTest {
    private lateinit var context:Context
    private val first=Row("track","one","First","Artist")
    private val second=Row("track","two","Second","Artist")
    @Before fun setup(){context=InstrumentationRegistry.getInstrumentation().targetContext.createDeviceProtectedStorageContext();clear()}
    @After fun clear(){if(::context.isInitialized){context.deleteSharedPreferences("saved_playlist_index");resetMusicTestDb(context);File(context.filesDir,"saved-playlists").deleteRecursively()}}
    @Test fun aSavedSnapshotSurvivesMixCacheRefreshAndStoreRecreation() {
        val input=mutableListOf(first,second,first)
        val saved=SavedPlaylists(context).save("Keep this mix",input)
        input.clear()
        context.getSharedPreferences("daily_mixes",Context.MODE_PRIVATE).edit().clear().commit()
        val restored=SavedPlaylists(context).get(saved.row.key)!!
        assertEquals(listOf(first,second,first),restored.tracks)
        assertEquals(saved.id,restored.id)
    }
    @Test fun renamePreservesIdentityAndTrackOrder() {
        val store=SavedPlaylists(context);val saved=store.save("Original",listOf(second,first))
        store.rename(saved.id,"Renamed")
        val reloaded=SavedPlaylists(context)
        assertEquals("Renamed",reloaded.list().single().title)
        assertEquals(listOf(second,first),reloaded.get(saved.id)!!.tracks)
    }
    @Test fun deletingOnePlaylistDoesNotTouchAnother() {
        val store=SavedPlaylists(context);val a=store.save("A",listOf(first));val b=store.save("B",listOf(second))
        store.delete(a.row.key)
        assertNull(store.get(a.id));assertEquals(b,store.get(b.id))
        assertEquals(listOf(b.row),store.list())
    }
    @Test fun aCompletedFileIsRecoveredWhenItsIndexIsMissing() {
        val saved=SavedPlaylists(context).save("Recovered",listOf(first))
        context.deleteSharedPreferences("saved_playlist_index")
        val store=SavedPlaylists(context)
        assertEquals(listOf(saved.row),store.list());assertEquals(saved,store.get(saved.id))
    }
    @Test fun pathTraversalIsRejected() {
        try { SavedPlaylists(context).get("../private_account");fail() }catch(_:UserError){}
    }
    @Test fun snapshotsAboveTheOldCapRemainComplete() {
        val saved=SavedPlaylists(context).save("More than 500",List(501){first})
        assertEquals(501,SavedPlaylists(context).get(saved.id)!!.tracks.size)
        assertEquals(501,saved.occurrenceIds.toSet().size)
    }
}
