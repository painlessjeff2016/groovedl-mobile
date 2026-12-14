package org.groovedl.android

import org.junit.Assert.*
import org.junit.Test

class ListeningTrackerTest {
    private val song=Row("track","one","Song","Artist")
    private val recorded=mutableListOf<ListenEvent>()
    private val tracker=ListeningTracker { row,at,heard -> recorded.add(ListenEvent(row,at,heard)) }
    private fun tick(second:Int)=tracker.tick(second*1000L,1_800_000_000_000L+second*1000)
    @Test fun anInstantSkipIsNotAPlay() {
        tracker.state(song,240000,true,0,0,true)
        (1..3).forEach(::tick)
        tracker.state(song.copy(id="two"),240000,true,3000,3000,true)
        assertTrue(recorded.isEmpty())
    }
    @Test fun thirtySecondsOfPlaybackCountsExactlyOnce() {
        tracker.state(song,240000,true,0,0,true)
        (1..29).forEach(::tick);assertTrue(recorded.isEmpty())
        (30..90).forEach(::tick);assertEquals(1,recorded.size)
        assertEquals(song,recorded.single().track)
    }
    @Test fun pausedTimeDoesNotEarnCredit() {
        tracker.state(song,240000,true,0,0,true)
        (1..20).forEach(::tick)
        tracker.state(song,240000,false,20000,20000)
        (21..100).forEach(::tick);assertTrue(recorded.isEmpty())
        tracker.state(song,240000,true,100000,100000)
        (101..110).forEach(::tick);assertEquals(1,recorded.size)
    }
    @Test fun shortSongsQualifyAfterHalfTheirDuration() {
        tracker.state(song,8000,true,0,0,true)
        (1..3).forEach(::tick);assertTrue(recorded.isEmpty())
        tick(4);assertEquals(1,recorded.size)
    }
    @Test fun aRepeatOfTheSameRecordingIsANewListeningOccurrence() {
        tracker.state(song,240000,true,0,0,true)
        (1..30).forEach(::tick)
        tracker.state(song,240000,true,30000,30000,true)
        (31..60).forEach(::tick);assertEquals(2,recorded.size)
    }
    @Test fun transitionsCreditThePreviousTrackBeforeResetting() {
        tracker.state(song,240000,true,0,0,true)
        (1..29).forEach(::tick)
        tracker.state(song.copy(id="two"),240000,true,30000,30000,true)
        assertEquals(song,recorded.single().track)
        (31..59).forEach(::tick);assertEquals(1,recorded.size)
        tick(60);assertEquals("two",recorded.last().track.id)
    }
    @Test fun aLongClockJumpDoesNotInventMinutesOfListening() {
        tracker.state(song,240000,true,0,0,true)
        tracker.tick(600000,600000);assertTrue(recorded.isEmpty())
    }
}
