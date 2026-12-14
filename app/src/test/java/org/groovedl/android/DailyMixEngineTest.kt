package org.groovedl.android

import org.junit.Assert.*
import org.junit.Test

class DailyMixEngineTest {
    private val now=1_800_000_000_000L
    private val day="2027-01-15"
    private fun track(id:String,artist:String="Creed",title:String="Song $id")=Row("track",id,title,artist,duration=240000)
    @Test fun noTasteDoesNotInventPersonalisation() {
        assertTrue(DailyMixEngine.build(day,now,emptyList(),emptyList(),emptyList(),listOf(track("discovery"))).isEmpty())
    }
    @Test fun aSingleFavouriteCanSeedAUsefulMix() {
        val favourite=track("favourite")
        val mix=DailyMixEngine.build(day,now,listOf(favourite),emptyList(),emptyList(),(1..20).map { track("new$it") }).single()
        assertTrue(mix.tracks.contains(favourite));assertEquals(21,mix.tracks.size)
        assertEquals(listOf("Creed"),mix.artists)
    }
    @Test fun familiarRecordingsAndDeeperCutsAreBothRepresented() {
        val favourites=(1..20).map { track("fav$it") }
        val new=(1..40).map { track("new$it") }
        val mix=DailyMixEngine.build(day,now,favourites,emptyList(),emptyList(),new).single()
        assertEquals(30,mix.tracks.size)
        assertTrue(mix.tracks.any { it in favourites });assertTrue(mix.tracks.any { it in new })
    }
    @Test fun alternateAlbumEditionsDoNotRepeatTheSameSong() {
        val favourite=track("original",title="Torn")
        val mixes=DailyMixEngine.build(day,now,listOf(favourite),emptyList(),emptyList(),listOf(track("other-album",title="Torn"),track("original",title="Changed title")))
        assertEquals(listOf(favourite),mixes.single().tracks)
    }
    @Test fun unrelatedSearchHitsDoNotLeakIntoTheMix() {
        val mix=DailyMixEngine.build(day,now,listOf(track("a")),emptyList(),emptyList(),listOf(track("b","Stray Kids","Creed"),track("c","Creedence Clearwater Revival")))
        assertEquals(listOf("a"),mix.single().tracks.map { it.id })
    }
    @Test fun qualifiedListeningCountsAndDecaysWithAge() {
        val old=ListenEvent(track("old","Old Artist"),now-80*86400000L,30000)
        val recent=ListenEvent(track("recent","Recent Artist"),now-1000,30000)
        val prefs=DailyMixEngine.preferences(emptyList(),emptyList(),listOf(old,recent),now)
        assertEquals("Recent Artist",prefs.first().name)
        val repeated=DailyMixEngine.preferences(emptyList(),emptyList(),List(4){recent}+ListenEvent(track("once","Once Artist"),now-1000,30000),now)
        assertEquals("Recent Artist",repeated.first().name)
    }
    @Test fun futureAndExpiredEventsDoNotBecomeSeeds() {
        val events=listOf(ListenEvent(track("future"),now+1000,30000),ListenEvent(track("expired"),now-100*86400000L,30000))
        assertTrue(DailyMixEngine.build(day,now,emptyList(),emptyList(),events,emptyList()).isEmpty())
    }
    @Test fun dailyRotationIsRepeatableAndRefreshable() {
        val favourites=listOf(track("seed"));val discoveries=(1..40).map { track("new$it") }
        fun build(d:String,variation:String="")=DailyMixEngine.build(d,now,favourites,emptyList(),emptyList(),discoveries,variation)
        assertEquals(build(day),build(day))
        assertNotEquals(build(day).single().tracks,build("2027-01-16").single().tracks)
        assertNotEquals(build(day).single().tracks,build(day,"manual-refresh").single().tracks)
    }
    @Test fun multipleTastesProduceSeparateBoundedMixes() {
        val seeds=listOf(track("seed1","Creed"),track("seed2","Metallica"),track("seed3","Angine de Poitrine"))
        val discoveries=seeds.flatMap { seed -> (1..35).map { track(seed.id+it,seed.artist) } }
        val mixes=DailyMixEngine.build(day,now,seeds,emptyList(),emptyList(),discoveries)
        assertEquals(3,mixes.size);assertTrue(mixes.all { it.tracks.size<=30 })
        assertEquals(3,mixes.first().tracks.map { it.artist }.toSet().size)
        val ids=mixes.flatMap { it.tracks }.map { it.key };assertEquals(ids.size,ids.toSet().size)
    }
    @Test fun creditsAreMatchedWithoutConfusingSimilarBandNames() {
        assertTrue(DailyMixEngine.artistMatches("Earth, Wind & Fire","Earth, Wind & Fire"))
        assertTrue(DailyMixEngine.artistMatches("Artist A feat. Artist B","Artist A"))
        assertFalse(DailyMixEngine.artistMatches("Creedence Clearwater Revival","Creed"))
        assertTrue(DailyMixEngine.artistMatches("ANGINE DE POITRINE","Angine de Poitrine"))
    }
    @Test fun largeTasteProfilesRemainDeterministicAndBounded() {
        val favourites=(1..400).map { track("fav$it") }
        val catalogue=(1..200).map { track("new$it") }
        for(i in 1..10) {
            val result=DailyMixEngine.build("2027-01-$i",now,favourites,emptyList(),emptyList(),catalogue)
            assertEquals(30,result.single().tracks.size)
            assertEquals(result,DailyMixEngine.build("2027-01-$i",now,favourites,emptyList(),emptyList(),catalogue))
        }
    }
    @Test fun cachedMixRoundTripRetainsCanonicalTracks() {
        val mix=DailyMixEngine.build(day,now,listOf(track("seed")),emptyList(),emptyList(),emptyList()).single()
        assertEquals(mix,DailyMix.parse(mix.json()))
        assertEquals("mix:${mix.id}",mix.row.key)
    }
}
