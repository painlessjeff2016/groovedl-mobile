package org.groovedl.android

import org.junit.Assert.*
import org.junit.Test

class PlaybackSnapshotTest {
    private val a=Row("track","a","A","Artist",duration=90000)
    private val b=Row("track","b","B","Artist",duration=180000)
    @Test fun duplicateQueueOccurrencesRetainTheirOwnIndexPositionAndRadioSeed() {
        val radio=RadioSeed.song(a)
        val state=PlaybackSnapshot(listOf(PlaybackEntry(a),PlaybackEntry(b,radio),PlaybackEntry(a)),2,45678,true,2,listOf(1,2,0))
        assertEquals(state,PlaybackSnapshot.parse(state.json()))
    }
    @Test fun emptyCheckpointIsARealClearedQueue() {
        val state=PlaybackSnapshot.parse(PlaybackSnapshot.EMPTY.copy(shuffle=true,repeat=1).json())
        assertTrue(state.entries.isEmpty());assertTrue(state.shuffle);assertEquals(1,state.repeat);assertEquals(0L,state.positionMs)
    }
    @Test fun legacyQueueKeepsOrderButCannotInventAnOldPlayheadPosition() {
        val state=PlaybackSnapshot.legacy(listOf(b,a,b))
        assertEquals(listOf(b,a,b),state.entries.map { it.track });assertEquals(0,state.index);assertEquals(0L,state.positionMs)
    }
    @Test fun badIndexPositionAndShuffleOrderAreSafelyNormalized() {
        val json=PlaybackSnapshot(listOf(PlaybackEntry(a),PlaybackEntry(b))).json().put("index",999).put("positionMs",Long.MAX_VALUE).put("repeat",99).put("order",org.json.JSONArray(listOf(1,1)))
        val state=PlaybackSnapshot.parse(json)
        assertEquals(1,state.index);assertEquals(86_400_000L,state.positionMs);assertEquals(0,state.repeat);assertEquals(listOf(0,1),state.order)
    }
    @Test fun negativePositionDoesNotSurviveReload() {
        val state=PlaybackSnapshot.parse(PlaybackSnapshot(listOf(PlaybackEntry(a)),positionMs=-1).json())
        assertEquals(0L,state.positionMs)
    }
    @Test fun malformedOptionalRadioContextDoesNotDiscardTheQueue() {
        val json=PlaybackSnapshot(listOf(PlaybackEntry(a))).json()
        json.getJSONArray("entries").getJSONObject(0).put("radio",org.json.JSONObject().put("kind","song").put("artist","").put("title","Fixture"))
        val saved=PlaybackSnapshot.parse(json)
        assertEquals(a,saved.entries.single().track);assertNull(saved.entries.single().radio)
    }
    @Test fun persistedDataContainsCatalogueMetadataOnly() {
        val json=PlaybackSnapshot(listOf(PlaybackEntry(a,RadioSeed.song(a)))).json().toString()
        assertFalse(json.contains("tido://"));assertFalse(json.contains("Authorization"));assertFalse(json.contains("quality"))
    }
}
