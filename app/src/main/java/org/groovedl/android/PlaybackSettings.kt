package org.groovedl.android

import android.content.Context
import java.util.concurrent.atomic.AtomicLong

class PlaybackSettings(context:Context) {
    private val prefs=context.getSharedPreferences("playback_options",Context.MODE_PRIVATE)
    val revision=AtomicLong(0)
    var continuePlaying:Boolean
        get()=prefs.getBoolean("continue_playing",false)
        set(value) { prefs.edit().putBoolean("continue_playing",value).apply();revision.incrementAndGet() }
}

/** A late lookup must never resurrect a cleared/stopped/replaced queue. */
data class ContinuationState(val enabled:Boolean,val playingIntent:Boolean,val repeatOff:Boolean,val eligible:Boolean,
    val revision:Long,val settingsRevision:Long,val tail:String,val index:Int,val count:Int,val ended:Boolean)
class ContinuationGate {
    data class Ticket(val state:ContinuationState)
    private var pending:Ticket?=null
    private var lastAttempt:ContinuationState?=null
    fun begin(state:ContinuationState):Ticket? {
        if(pending!=null||!state.enabled||!state.playingIntent||!state.repeatOff||!state.eligible||state.count==0||state.index!=state.count-1)return null
        if(lastAttempt==state)return null
        return Ticket(state).also { pending=it;lastAttempt=state }
    }
    fun complete(ticket:Ticket,current:ContinuationState):Boolean {
        if(pending!==ticket)return false
        pending=null
        val old=ticket.state
        return current.enabled&&current.playingIntent&&current.repeatOff&&current.eligible&&old.revision==current.revision&&
            old.settingsRevision==current.settingsRevision&&old.tail==current.tail&&old.index==current.index&&old.count==current.count
    }
}
