package org.groovedl.android

import org.junit.Assert.*
import org.junit.Test

class ContinuationGateTest {
    private val state=ContinuationState(true,true,true,true,4,2,"track:last",1,2,false)
    @Test fun prefetchIsSingleFlightAndSurvivesNaturalEnd() {
        val gate=ContinuationGate();val ticket=gate.begin(state)!!
        assertNull(gate.begin(state))
        assertTrue(gate.complete(ticket,state.copy(ended=true)))
    }
    @Test fun clearingOrReplacingAQueueInvalidatesLateResults() {
        for(changed in listOf(state.copy(count=0,index=-1,revision=5),state.copy(revision=5),state.copy(tail="track:another"))) {
            val gate=ContinuationGate();assertFalse(gate.complete(gate.begin(state)!!,changed))
        }
    }
    @Test fun stoppingPausingAndTurningTheOptionOffAreRespected() {
        for(changed in listOf(state.copy(playingIntent=false),state.copy(enabled=false),state.copy(settingsRevision=3),state.copy(eligible=false),state.copy(repeatOff=false))) {
            val gate=ContinuationGate();assertFalse(gate.complete(gate.begin(state)!!,changed))
        }
    }
    @Test fun aFailedPrefetchDoesNotCreateAnUnboundedRetryLoop() {
        val gate=ContinuationGate();val first=gate.begin(state)!!
        gate.complete(first,state)
        assertNull(gate.begin(state))
        val ended=state.copy(ended=true)
        val retry=gate.begin(ended)!!;gate.complete(retry,ended)
        assertNull(gate.begin(ended))
    }
    @Test fun ordinaryPlaybackAndRepeatNeverRequestContinuation() {
        val gate=ContinuationGate()
        for(value in listOf(state.copy(enabled=false),state.copy(eligible=false),state.copy(index=0),state.copy(repeatOff=false),state.copy(playingIntent=false)))assertNull(gate.begin(value))
    }
}
