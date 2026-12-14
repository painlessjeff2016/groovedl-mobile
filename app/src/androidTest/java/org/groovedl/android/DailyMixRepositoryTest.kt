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
    private lateinit var context:Context
    private lateinit var library:LibraryStore
    private lateinit var api:TidoApi
    private var day="2027-01-15"
    private var now=System.currentTimeMillis()
    private val first=Row("track","fixture-a","A favourite","Fixture Artist")
    private fun repository()=DailyMixRepository(context,library,api,{day},{now})
    // Production uses credential-protected storage; fixtures are kept in the other domain.
    @Before fun setup() {
        context=InstrumentationRegistry.getInstrumentation().targetContext.createDeviceProtectedStorageContext()
        clear()
        library=LibraryStore(context);api=TidoApi(SessionStore(context))
    }
    @After fun clear() { if(::context.isInitialized)for(name in listOf("library","daily_mixes","private_account"))context.deleteSharedPreferences(name) }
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
    @Test fun todaysMixIsStableUntilExplicitlyRefreshed() {
        library.toggle("favorites",first)
        val repo=repository();val original=repo.getOrGenerate()
        val second=Row("track","fixture-b","New favourite","Another Artist")
        library.toggle("favorites",second)
        assertEquals(original,repo.getOrGenerate())
        val refreshed=repo.getOrGenerate(true)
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
        library.recent(first)
        assertTrue(library.mixRecent(now).isEmpty())
        assertTrue(repository().getOrGenerate().isEmpty())
    }
    @Test fun oldRecentPlaysProvideUpgradeSeedsOnly() {
        context.deleteSharedPreferences("library")
        context.getSharedPreferences("library",Context.MODE_PRIVATE).edit()
            .putString("recent",JSONArray().put(first.json()).toString()).commit()
        val migrated=LibraryStore(context)
        assertEquals(listOf(first),migrated.mixRecent(System.currentTimeMillis()))
        migrated.recent(first.copy(id="new-skip"))
        assertEquals(listOf(first),migrated.mixRecent(System.currentTimeMillis()))
        assertTrue(migrated.mixRecent(System.currentTimeMillis()+31*86400000L).isEmpty())
    }
}
