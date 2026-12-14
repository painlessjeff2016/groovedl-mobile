package org.groovedl.android

/** Counts elapsed playing time, not playhead position; seeks and paused time earn no credit. */
class ListeningTracker(private val record: (Row, Long, Long)->Unit) {
    private var row: Row?=null
    private var duration=0L
    private var playing=false
    private var last=0L
    private var heard=0L
    private var recorded=false
    fun state(track: Row?, durationMs: Long, isPlaying: Boolean, elapsed: Long, wall: Long, transition: Boolean=false) {
        accumulate(elapsed,wall)
        if(transition || track?.key!=row?.key) { row=track;heard=0;recorded=false;duration=0 }
        if(durationMs>0)duration=durationMs
        playing=isPlaying;last=elapsed
    }
    fun tick(elapsed: Long, wall: Long) { accumulate(elapsed,wall);last=elapsed }
    private fun accumulate(elapsed: Long, wall: Long) {
        if(playing)heard+=(elapsed-last).coerceIn(0,5000)
        val track=row
        val threshold=if(duration>0)(duration/2).coerceIn(1000,30000)else 30000L
        if(!recorded&&track!=null&&heard>=threshold) { recorded=true;record(track,wall,heard) }
    }
}
