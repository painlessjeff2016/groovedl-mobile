package org.groovedl.android

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@UnstableApi
@RunWith(AndroidJUnit4::class)
class DailyMixRepositoryTest {
    private lateinit var context:MusicFixtureContext
    private lateinit var library:LibraryStore
    private lateinit var api:TidoApi
    private var day="2027-01-15"
    private var now=System.currentTimeMillis()
    private val first=Row("track","fixture-a","A favourite","Fixture Artist")
    private fun repository()=DailyMixRepository(context,library,api,{day},{now})
    // Production uses credential-protected storage; fixtures are kept in the other domain.
    @Before fun setup() {
        context=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext.createDeviceProtectedStorageContext())
        library=LibraryStore(context);api=TidoApi(SessionStore(context))
    }
    @After fun clear() {
        if(::context.isInitialized){
            // Drain this fixture's asynchronous writes before removing its isolated storage.
            for(name in listOf("library","daily_mixes","private_account"))context.getSharedPreferences(name,Context.MODE_PRIVATE).edit().clear().commit()
            context.dispose()
        }
    }
    @Test fun favouritesOnlyStarterMixPersistsWithoutCredentials() {
        library.toggle("favorites",first)
        val original=repository().getOrGenerate()
        assertEquals(listOf(first),original.single().tracks)
        val restored=repository()
        assertEquals(original,restored.cached())
        assertEquals(first,api.rows[first.key])
        val metadata=original.single().row.mediaItem().mediaMetadata
        assertEquals(true,metadata.isBrowsable);assertEquals(true,metadata.isPlayable)
    }
    @Test fun todaysMixIsStableAsListeningChangesButFavouritesInvalidateIt() {
        library.toggle("favorites",first)
        val repo=repository();val original=repo.getOrGenerate()
        val second=Row("track","fixture-b","New favourite","Another Artist")
        library.listened(second,now,30000)
        assertEquals(original,repo.getOrGenerate())
        library.toggle("favorites",second)
        val refreshed=repo.getOrGenerate()
        assertTrue(refreshed.flatMap { it.tracks }.contains(second))
        assertNotNull(repo.find(original.single().row.key))
    }
    @Test fun aNewCalendarDayCreatesANewRotation() {
        library.toggle("favorites",first)
        val repo=repository();val original=repo.getOrGenerate()
        day="2027-01-16";now+=86400000L
        val next=repo.getOrGenerate()
        assertNotEquals(original.single().id,next.single().id)
        assertEquals(day,repo.currentDay)
    }
    @Test fun qualifiedHistorySurvivesStoreRecreationAndSeedsMixes() {
        library.listened(first,now,30000)
        val restored=LibraryStore(context)
        assertEquals(first,restored.history().single().track)
        assertEquals(30000L,restored.history().single().heardMs)
        assertEquals(listOf(first),repository().getOrGenerate().single().tracks)
    }
    @Test fun newlySkippedTracksAreNotTreatedAsTaste() {
        assertTrue(repository().cached().isEmpty())
        library.recent(first)
        assertTrue(library.mixRecent(now).isEmpty())
        assertTrue(repository().getOrGenerate().isEmpty())
    }
    @Test fun anotherFixturesQualifiedHistoryCacheCannotSeedANewSkip() {
        val previous=MusicFixtureContext(context.baseContext)
        try{
            val oldLibrary=LibraryStore(previous);oldLibrary.listened(first,now,30000)
            val old=DailyMixRepository(previous,oldLibrary,TidoApi(SessionStore(previous)),{day},{now})
            assertEquals(listOf(first),old.getOrGenerate().single().tracks)
            library.recent(first)
            assertTrue(library.mixRecent(now).isEmpty())
            assertTrue(repository().cached().isEmpty())
            assertTrue(repository().getOrGenerate().isEmpty())
            assertEquals(listOf(first),old.cached().single().tracks)
        }finally{
            for(name in listOf("library","daily_mixes","private_account"))previous.getSharedPreferences(name,Context.MODE_PRIVATE).edit().clear().commit()
            previous.dispose()
        }
    }
    @Test fun oldRecentPlaysProvideUpgradeSeedsOnly() {
        context.getSharedPreferences("library",Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("library",Context.MODE_PRIVATE).edit()
            .putString("recent",JSONArray().put(first.json()).toString()).commit()
        resetMusicTestDb(context)
        val migrated=LibraryStore(context)
        assertEquals(listOf(first),migrated.mixRecent(System.currentTimeMillis()))
        migrated.recent(first.copy(id="new-skip"))
        assertEquals(listOf(first),migrated.mixRecent(System.currentTimeMillis()))
        assertTrue(migrated.mixRecent(System.currentTimeMillis()+31*86400000L).isEmpty())
    }
    @Test fun newFavouriteTrackRegeneratesTodaysCachedMix() {
        library.toggle("favorites",first);val repo=repository();repo.getOrGenerate()
        val other=first.copy(id="other-artist",artist="Metallica",title="Another fixture")
        library.toggle("favorites",other)
        assertTrue(repo.getOrGenerate().flatMap { it.tracks }.any { it.key==other.key })
    }
    @Test fun favouriteArtistCanUseTheirCachedCatalogueWithoutFavouriteSongs() {
        val cached=DailyMix("cached","Cached",listOf(first.artist),listOf(first,first.copy(id="wrong",artist="Unrelated")))
        context.getSharedPreferences("daily_mixes",Context.MODE_PRIVATE).edit().putString("snapshots",JSONArray().put(org.json.JSONObject().put("day",day).put("at",now).put("complete",true).put("hadAccount",false).put("mixes",JSONArray().put(cached.json()))).toString()).commit()
        library.toggle("artists",Row("artist","fixture-artist",first.artist))
        val repo=repository();assertEquals(listOf(first),repo.getOrGenerate().flatMap { it.tracks })
        library.toggle("artists",Row("artist","fixture-artist",first.artist))
        assertTrue(repo.getOrGenerate().isEmpty());assertTrue(repo.cached().isEmpty())
    }

}
