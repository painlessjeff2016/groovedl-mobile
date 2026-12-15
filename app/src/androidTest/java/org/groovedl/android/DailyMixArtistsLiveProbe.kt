package org.groovedl.android

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Optional private emulator fixture; no credentials, favourites or audio are published. */
@RunWith(AndroidJUnit4::class)
class DailyMixArtistsLiveProbe {
    @Test fun favouriteArtistAloneGeneratesARealCatalogueMix() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("live_artist_mix")=="1")
        assumeTrue(Build.MODEL.contains("sdk",true)||Build.FINGERPRINT.contains("generic"))
        val context=InstrumentationRegistry.getInstrumentation().targetContext;val app=context.applicationContext as GrooveApplication
        assumeTrue(app.library.history().isEmpty()&&app.library.mixRecent().isEmpty())
        val file=File(context.cacheDir,"live-private-setup.json");assertTrue(file.isFile)
        val profile=Profile.parse(JSONObject(file.readText()));file.delete();app.api.importProfile(profile)
        val beforeTracks=app.library.list("favorites");val beforeArtists=app.library.list("artists")
        try {
            val artist=app.api.search("Metallica","artists").first { it.title=="Metallica" }
            app.library.save("favorites",emptyList());app.library.save("artists",listOf(artist))
            val mixes=app.dailyMixes.getOrGenerate(true)
            assertTrue(mixes.isNotEmpty());assertTrue(mixes.flatMap { it.tracks }.isNotEmpty())
            assertTrue(mixes.flatMap { it.tracks }.all { DailyMixEngine.artistMatches(it.artist,artist.title) })
            assertTrue(app.library.list("favorites").isEmpty());assertTrue(app.library.history().isEmpty())
            println("Favourite-artist-only live mix: ${mixes.size} mix(es), ${mixes.sumOf { it.tracks.size }} tracks")
        }finally { app.library.save("favorites",beforeTracks);app.library.save("artists",beforeArtists);app.account.clear() }
    }
}
