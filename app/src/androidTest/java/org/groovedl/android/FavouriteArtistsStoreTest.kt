package org.groovedl.android

import android.content.Context
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FavouriteArtistsStoreTest {
    private lateinit var context:Context
    private val artist=Row("artist","fixture-artist","Fixture artist",artwork="https://art.example/fixture.jpg")
    @Before fun setup(){
        assumeTrue(Build.MODEL.contains("sdk",true)||Build.FINGERPRINT.contains("generic"))
        context=InstrumentationRegistry.getInstrumentation().targetContext.createDeviceProtectedStorageContext();clear()
    }
    @After fun clear(){if(::context.isInitialized)context.getSharedPreferences("library",Context.MODE_PRIVATE).edit().clear().commit().also{resetMusicTestDb(context)}}
    @Test fun savedArtistsKeepTheirCanonicalIdAndArtworkAcrossStoreInstances() {
        assertTrue(LibraryStore(context).toggle("artists",artist))
        val restored=LibraryStore(context)
        assertEquals(listOf(artist),restored.list("artists"));assertEquals(artist,restored.find(artist.key))
    }
    @Test fun savingAndRemovingAnArtistDoesNotTouchFavouriteSongs() {
        val store=LibraryStore(context);val track=Row("track",artist.id,"Fixture song",artist.title)
        store.toggle("favorites",track);store.toggle("artists",artist)
        assertFalse(store.toggle("artists",artist));assertTrue(store.list("artists").isEmpty());assertEquals(listOf(track),store.list("favorites"))
    }
    @Test fun artistsWithTheSameNameRemainDistinctById() {
        val store=LibraryStore(context);val other=artist.copy(id="another-artist")
        store.toggle("artists",artist);store.toggle("artists",other);store.toggle("artists",artist)
        assertEquals(listOf(other),store.list("artists"))
    }
}
