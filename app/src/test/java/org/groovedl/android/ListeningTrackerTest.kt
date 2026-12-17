package org.groovedl.android

import org.junit.Assert.*
import org.junit.Test

class ListeningTrackerTest {
    @Test fun qualifiedResumeDoesNotCountAgainButAnActualRepeatDoes() {
        val id=uuid();val events=mutableListOf<QualifiedListen>()
        val tracker=ListeningTracker.durable(initial=ListeningCheckpoint(id,song,30000,240000,"queue",true)){events+=it;true}
        tracker.state(song,240000,true,0,100000,queueContext="queue")
        (1..30).forEach{tracker.tick(it*1000L,100000+it*1000L)}
        assertTrue(events.isEmpty())
        tracker.state(song,240000,true,30000,130000,true,"queue")
        (31..60).forEach{tracker.tick(it*1000L,100000+it*1000L)}
        assertEquals(1,events.size);assertNotEquals(id,events.single().id)
    }
    @Test fun unqualifiedResumeRetainsRandomIdentityAndMeasuredCredit() {
        val id=uuid();val events=mutableListOf<QualifiedListen>()
        val tracker=ListeningTracker.durable(initial=ListeningCheckpoint(id,song,20000,null,"queue")){events+=it;true}
        tracker.state(song,0,true,0,100000,queueContext="queue")
        (1..10).forEach{tracker.tick(it*1000L,100000+it*1000L)}
        assertEquals(id,events.single().id);assertEquals(30000L,events.single().heardMs);assertNull(events.single().durationMs)
    }
    @Test fun acceptedSharedQualificationBoundariesMatchProductionAdmission() {
        val bytes=javaClass.classLoader!!.getResourceAsStream("contract/listening-qualification.json")!!.use{it.readBytes()}
        assertEquals("43a756215dbd4a351159d93e7c46e787877a5d55fa5369da89cbb1b591bd7998",java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)})
        val cases=org.json.JSONArray(bytes.toString(Charsets.UTF_8));assertEquals(15,cases.length())
        for(i in 0 until cases.length()) {
            val c=cases.getJSONObject(i)
            assertEquals(c.getString("name"),c.getBoolean("valid"),HistoryQualification.valid(c.getLong("heard_ms"),if(c.isNull("duration_ms"))null else c.getLong("duration_ms"),c.getString("provenance")))
        }
    }
    @Test fun durableRetryRetainsOriginalUuidTimestampHeardAndObservedDuration() {
        val attempts=mutableListOf<QualifiedListen>()
        val t=ListeningTracker.durable {attempts+=it;attempts.size>=3}
        t.state(song,1999,true,0,10000,true)
        t.tick(1000,11000);t.tick(2000,12000);t.tick(3000,13000)
        assertEquals(3,attempts.size);assertEquals(1,attempts.distinct().size)
        assertEquals(1999L,attempts.first().durationMs);assertEquals(1000L,attempts.first().heardMs)
        assertEquals(11000L,attempts.first().at)
        t.tick(4000,14000);assertEquals(3,attempts.size)
    }
    @Test fun measuredUnknownDurationStaysNullAndRepeatedPlaysHaveDistinctIds() {
        val events=mutableListOf<QualifiedListen>();val t=ListeningTracker.durable{events+=it;true}
        t.state(song,0,true,0,10000,true)
        (1..30).forEach{t.tick(it*1000L,10000+it*1000L)}
        t.state(song,0,true,30000,40000,true)
        (31..60).forEach{t.tick(it*1000L,10000+it*1000L)}
        assertEquals(2,events.size);assertTrue(events.all{it.durationMs==null});assertNotEquals(events[0].id,events[1].id)
    }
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
