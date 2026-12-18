package org.groovedl.android

import org.groovedl.server.*

/** Explicit reviewed B snapshot. No catalogue guessing, provider requests or account adoption. */
class ReviewedResourceSource private constructor(private val db:LocalMusicDatabase,private val scope:String,
    private val snapshot:PendingEdit,private val entries:List<LocalEntry>) {
    companion object {
        fun review(db:LocalMusicDatabase,scope:String,operation:String):ReviewedResourceSource {
            if(scope==LocalMusicDatabase.UNOWNED)throw UserError("Unowned data requires explicit adoption first.")
            val op=db.outbox(scope).singleOrNull{it.id==operation}?:throw UserError("Owned source operation not found.")
            if(op.record.collection !in setOf("library","playlist") || op.record.collection=="library"&&op.record.id!="favorites")throw UserError("This source is outside Phase C.")
            return ReviewedResourceSource(db,scope,op,db.outboxEntries(scope,operation))
        }
    }
    /** Projection is provided only after separate explicit review; C never invents provider identities. */
    fun prepare(engine:ResourceEngine,resource:Resource,projection:ApprovedResourceIntent,confirmed:Boolean) {
        if(!confirmed||projection.sourceOperation!=snapshot.id||db.partitionKey(scope)!=engine.partition||projection.sourceRevision!=snapshot.record.revision)throw UserError("Review this exact source revision first.")
        if(snapshot.record.collection=="library" && resource!=Resource.FAVOURITES || snapshot.record.collection=="playlist" && resource!=Resource.LIBRARY)throw UserError("Resource does not match the reviewed source.")
        if(snapshot.record.collection=="playlist") {
            if(projection.key!=snapshot.record.id||projection.kind!="playlist"||projection.deleted!=snapshot.record.deleted)throw UserError("Playlist intent differs from the reviewed snapshot.")
            if(!projection.deleted) {
                val tracks=((projection.metadata as? JsonValue.Obj)?.fields?.get("tracks") as? JsonValue.Arr)?.items?:throw UserError("Playlist occurrences are required.")
                val ids=tracks.map{((it as? JsonValue.Obj)?.fields?.get("id") as? JsonValue.Str)?.value}
                if(ids!=entries.map{it.id})throw UserError("Preserve all reviewed occurrence identities and their order.")
            }
        }
        engine.prepare(resource,projection){
            val current=db.outbox(scope).singleOrNull{it.id==snapshot.id}
            current==snapshot && db.outboxEntries(scope,snapshot.id)==entries &&
                db.currentSnapshot(scope,snapshot.record.collection,snapshot.record.id)==(snapshot.record to entries)
        }
    }
}
