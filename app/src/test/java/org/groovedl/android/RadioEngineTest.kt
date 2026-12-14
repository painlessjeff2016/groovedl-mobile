package org.groovedl.android

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class RadioEngineTest {
    private val now=1_800_000_000_000L
    private fun track(id:String,artist:String="Creed",title:String="Song $id")=Row("track",id,title,artist)
    @Test fun artistRadioOnlyUsesTheChosenArtist() {
        val seed=RadioSeed("artist","Creed")
        val rows=RadioEngine.select(seed,listOf("Creed"),listOf(track("a"),track("b","Creedence Clearwater Revival"),track("c","Metallica")),emptyList(),random=Random(1))
        assertEquals(listOf("a"),rows.map { it.id })
    }
    @Test fun coListeningLinksAreLearnedLocallyAndBounded() {
        val seed=RadioSeed("song","Creed","Torn")
        val events=listOf(ListenEvent(track("a"),now-10000,30000),ListenEvent(track("b","Metallica"),now-20000,30000),ListenEvent(track("c","Unrelated"),now-5*86400000L,30000))
        assertEquals(listOf("Creed","Metallica"),RadioEngine.artists(seed,events,now))
        assertEquals(listOf("Creed"),RadioEngine.artists(seed,emptyList(),now))
    }
    @Test fun oldOrFutureHistoryDoesNotCreateAssociations() {
        val seed=RadioSeed("song","Creed","Torn")
        assertEquals(listOf("Creed"),RadioEngine.artists(seed,listOf(ListenEvent(track("a"),now+1000,30000),ListenEvent(track("b","Metallica"),now+2000,30000)),now))
    }
    @Test fun exclusionsCoverIdsAndAlternateAlbumEditions() {
        val seed=RadioSeed("artist","Creed")
        val rows=RadioEngine.select(seed,listOf("Creed"),listOf(track("a",title="Torn"),track("b",title="Torn"),track("c")),listOf(track("x",title="Torn")),random=Random(1))
        assertEquals(listOf("c"),rows.map { it.id })
    }
    @Test fun stationsHaveUniqueRecordingsAndRespectTheBatchLimit() {
        val pool=(1..100).map { track(it.toString()) }+track("alternate",title="Song 1")
        val selected=RadioEngine.select(RadioSeed("artist","Creed"),listOf("Creed"),pool,emptyList(),random=Random(1))
        assertEquals(30,selected.size)
        assertEquals(selected.size,selected.map(DailyMixEngine::recordingKey).toSet().size)
    }
    @Test fun radioContextRoundTripsWithoutCredentialsOrStreamAddresses() {
        val seed=RadioSeed("song","Creed","Torn")
        assertEquals(seed,RadioSeed.parse(seed.json()))
    }
}
