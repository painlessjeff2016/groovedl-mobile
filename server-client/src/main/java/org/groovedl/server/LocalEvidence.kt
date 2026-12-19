package org.groovedl.server

/**
 * The owner must serialize ALL edits (including other handles/processes) until block returns.
 * Invoke block synchronously, exactly once. Readers cannot acquire the vault or mutate the owner.
 * Lock order: local owner -> C writer -> credential backing lock -> manager state lock.
 * A point-in-time callback without an owner lease is deliberately not accepted by production APIs.
 */
interface ReviewedSource {
    fun <T> withLease(block:(current:()->Boolean)->T):T
}
interface RecoveryEvidence {
    fun <T> withLease(block:(read:()->JsonValue)->T):T
}
/** The default is genuinely immutable, not a callback to independently mutable data. */
object EmptyRecoveryEvidence:RecoveryEvidence {
    override fun <T> withLease(block:(()->JsonValue)->T):T=block{JsonValue.Null}
}
/** Owned in-memory evidence. Persistent evidence needs its own database writer lease implementation. */
class OwnedRecoveryEvidence(initial:JsonValue):RecoveryEvidence {
    private val lock=Any()
    private var lease:Any?=null
    private fun detach(value:JsonValue)=ExactJson.parse(bytes(value),1_000_000,4096)
    private var value=detach(initial)
    fun replace(next:JsonValue)=synchronized(lock) {
        need(lease==null) // Reject same-thread reentrant edits; other threads serialize after the lease.
        value=detach(next)
    }
    override fun <T> withLease(block:(()->JsonValue)->T):T=synchronized(lock) {
        need(lease==null);val token=Any();lease=token
        try{block{need(lease===token&&Thread.holdsLock(lock));detach(value)}}finally{lease=null}
    }
}
