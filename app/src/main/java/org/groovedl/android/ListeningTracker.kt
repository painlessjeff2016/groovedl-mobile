package org.groovedl.android

data class QualifiedListen(val id:String,val row:Row,val at:Long,val heardMs:Long,val durationMs:Long?,val context:String="")
data class ListeningCheckpoint(val id:String,val row:Row,val heardMs:Long,val durationMs:Long?,val context:String,val qualified:Boolean=false,val pending:List<QualifiedListen> = emptyList())

/** Elapsed playing time only. Random occurrence identity survives resume, never inferred from track/time. */
class ListeningTracker private constructor(private val persist:(QualifiedListen)->Boolean, initial:ListeningCheckpoint?,
    private val save:(ListeningCheckpoint)->Unit, restoredPending:List<QualifiedListen>) {
    constructor(record:(Row,Long,Long)->Unit):this({e->record(e.row,e.at,e.heardMs);true},null,{},emptyList())
    companion object {
        fun durable(initial:ListeningCheckpoint?=null,checkpoint:(ListeningCheckpoint)->Unit={},pending:List<QualifiedListen> = emptyList(),persist:(QualifiedListen)->Boolean)=ListeningTracker(persist,initial,checkpoint,pending)
    }
    private var row:Row?=initial?.row
    private var id=initial?.id?:uuid()
    private var context=initial?.context.orEmpty()
    private var duration=initial?.durationMs?:0L
    private var playing=false
    private var last=0L
    private var lastSave=0L
    private var heard=initial?.heardMs?:0L
    private var recorded=initial?.qualified==true||restoredPending.any{it.id==id}
    private val pending=java.util.ArrayDeque<QualifiedListen>(restoredPending)
    private fun checkpoint(elapsed:Long,force:Boolean=false) {
        val track=row?:return
        if(force||pending.isNotEmpty()||elapsed-lastSave>=5000) {
            save(ListeningCheckpoint(id,track,heard,duration.takeIf{it>0},context,recorded,pending.toList()));lastSave=elapsed
        }
    }
    fun state(track:Row?,durationMs:Long,isPlaying:Boolean,elapsed:Long,wall:Long,transition:Boolean=false,queueContext:String="") {
        accumulate(elapsed,wall)
        if(transition||track?.key!=row?.key) {
            checkpoint(elapsed,true)
            row=track;id=uuid();heard=0;recorded=false;duration=0
        }
        context=queueContext
        if(durationMs>0)duration=durationMs
        playing=isPlaying;last=elapsed;checkpoint(elapsed,true)
    }
    fun tick(elapsed:Long,wall:Long){accumulate(elapsed,wall);last=elapsed;checkpoint(elapsed)}
    private fun accumulate(elapsed:Long,wall:Long) {
        if(playing)heard+=(elapsed-last).coerceIn(0,5000)
        val track=row
        if(!recorded&&track!=null&&heard>=HistoryQualification.threshold(duration.takeIf{it>0})) {
            pending.add(QualifiedListen(id,track,wall,heard,duration.takeIf{it>0},context));recorded=true
        }
        while(pending.isNotEmpty()){if(!persist(pending.first))break;pending.removeFirst()}
    }
}
