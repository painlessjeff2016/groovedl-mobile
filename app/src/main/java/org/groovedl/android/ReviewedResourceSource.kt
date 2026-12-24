package org.groovedl.android

import org.groovedl.server.*

/** Explicit reviewed B snapshot. No catalogue guessing, provider requests or account adoption. */
class ReviewedResourceSource private constructor(private val db:LocalMusicDatabase,private val scope:String,
    private val snapshot:PendingEdit,private val entries:List<LocalEntry>,private val maximumBytes:Long):ReviewedSource {
    companion object {
        fun review(db:LocalMusicDatabase,scope:String,operation:String,maximumBytes:Long=Long.MAX_VALUE):ReviewedResourceSource {
            if(scope==LocalMusicDatabase.UNOWNED)throw UserError("Unowned data requires explicit adoption first.")
            val op=db.operation(scope,operation)?:throw UserError("Owned source operation not found.")
            if(op.record.collection !in setOf("library","playlist") || op.record.collection=="library"&&op.record.id!="favorites")throw UserError("This source is outside Phase C.")
            return db.withReviewedSource(scope,operation,maximumBytes){current,entries,_->
                if(current!=op)throw UserError("Source changed; review again.")
                ReviewedResourceSource(db,scope,op,entries,maximumBytes)
            }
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
        engine.prepare(resource,projection,this)
    }
    fun matches(expected:Pair<LocalRecord,List<LocalEntry>>?):Boolean = expected==(snapshot.record to entries)
    override fun <T> withLease(block:(()->Boolean)->T):T = db.withReviewedSource(scope,snapshot.id,maximumBytes){current,occurrences,record->
        block{current==snapshot && occurrences==entries && record==(snapshot.record to entries)}
    }
}
