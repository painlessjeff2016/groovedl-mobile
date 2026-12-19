package org.groovedl.server

/** Immutable synthetic fixture source; there is no mutable B record behind these probes. */
internal fun ResourceEngine.prepare(r:Resource,intent:ApprovedResourceIntent,read:()->Boolean)=prepare(r,intent,object:ReviewedSource {
    override fun <T> withLease(block:(()->Boolean)->T):T=block(read)
})
