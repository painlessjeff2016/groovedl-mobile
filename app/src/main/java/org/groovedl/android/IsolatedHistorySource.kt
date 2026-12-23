package org.groovedl.android

import org.groovedl.server.*

/** Explicit review only. Never attached to listening callbacks or inferred from current login. */
class IsolatedHistorySource(private val db:LocalMusicDatabase,private val scope:String,private val checkpoint:(String)->Unit={}) {
    fun prepare(engine:HistoryEngine,id:String,revision:Long,actualTrack:MediaRef,confirmed:Boolean) {
        if(!confirmed)throw UserError("Confirm the original played recording and history ownership first.")
        actualTrack.requireTarget()
        val record=db.get(scope,"history",id)?:throw UserError("History is unavailable; retained sources need review.")
        val f=jsonObject(record.payload)
        val event=if(f.text("provenance")=="legacy_qualified")ListeningEvent.legacyQualified(id,f.text("installation_id"),actualTrack,f.number("at_ms"),f.number("heard_ms"),true)
            else ListeningEvent.measured(id,f.text("installation_id"),actualTrack,f.number("at_ms"),f.number("heard_ms"),if(f.getValue("duration_ms")===JsonValue.Null)null else f.number("duration_ms"))
        val reserved=db.reserveHistorySource(scope,id,revision,engine.partition,event,true)
        checkpoint("history-reserved")
        val owner=object:ReviewedSource {
            override fun <T> withLease(block:(()->Boolean)->T):T=db.withHistorySource(scope,reserved,engine.partition,event){valid->block{valid}}
        }
        engine.enqueue(event,owner)
    }
}
class LocalPortableDrafts(private val db:LocalMusicDatabase,private val scope:String,override val partition:PartitionKey):AccountDraftEvidence {
    override fun <T> withLease(block:(()->JsonValue)->T):T=db.withPortableDrafts(scope,partition){value->block{value}}
}

/** Explicit old/fresh local ownership evidence; never an account adoption or replay. */
class LocalGenerationSources(private val db:LocalMusicDatabase,private val oldScope:String,private val freshScope:String,
    override val oldPartition:PartitionKey,override val freshPartition:PartitionKey):GenerationLocalEvidence {
    override fun <T> withLease(block:(()->JsonValue)->T):T=db.withGenerationSources(oldScope,freshScope,oldPartition,freshPartition){value->block{value}}
}
