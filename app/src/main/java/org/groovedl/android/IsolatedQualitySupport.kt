package org.groovedl.android

import org.groovedl.server.JsonValue
import org.groovedl.server.PortableQuality
import org.groovedl.server.PortableQualityPlan

/** Inspection only. Existing TidoApi.stream has no per-call quality/typed format-failure API. */
class IsolatedQualitySupport(private val sessions:SessionStore) {
    val automaticResolutionSupported=false
    val limitation="Portable requests cannot be safely resolved by the current adapter without per-request quality and typed format-only failures. Existing local playback is unchanged."
    fun inspect(preferences:JsonValue?,advertised:Set<String>,locallySupported:Set<String>):PortableQualityPlan=sessions.withCatalogueLease {
        val local=sessions.get()
        PortableQuality.plan(preferences,local?.quality?:"LOSSLESS",advertised,locallySupported,local!=null)
    }
    /** Actual format still comes from QualityReport; a request label is never used as this report. */
    fun actualFormat(report:QualityReport)=report
}
