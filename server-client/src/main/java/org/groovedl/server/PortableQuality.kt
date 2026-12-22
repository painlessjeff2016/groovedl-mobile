package org.groovedl.server

enum class ResolutionFailure { FORMAT_UNAVAILABLE, UNSUPPORTED_FORMAT, AUTHENTICATION, NETWORK, ENTITLEMENT, ENCRYPTION, OTHER }
class PortableQualityPlan internal constructor(val candidates:List<String>,val unsupported:Boolean,val providerAvailable:Boolean) {
    override fun toString()="[portable quality plan]"
}
object PortableQuality {
    private val supported=setOf("LOW","HIGH","LOSSLESS","HIRES")
    fun plan(preferences:JsonValue?,local:String,advertised:Set<String>,localSupport:Set<String>,tidoAvailable:Boolean):PortableQualityPlan {
        val f=(preferences as? JsonValue.Obj)?.fields.orEmpty()
        val version=f["schema_version"];val usable=version==JsonValue.Num("1")
        val provider=if(usable)(f["provider_preference"] as? JsonValue.Str)?.value else null
        val intent=if(usable)(f["quality_intent"] as? JsonValue.Str)?.value else null
        val fallback=intent !in setOf("data_saver","standard","lossless_preferred","hires_preferred")
        // MAX is a local historical request only; never an alias authored by portable intent.
        val requests=when(intent){"data_saver"->listOf("LOW");"standard"->listOf("HIGH","LOW");"lossless_preferred"->listOf("LOSSLESS","HIGH","LOW");"hires_preferred"->listOf("HIRES","LOSSLESS","HIGH");else->listOf(local)}
        val allowed=advertised.intersect(localSupport).intersect(if(fallback)supported+"MAX"else supported)
        val malformed=usable&&(("quality_intent" in f&&f["quality_intent"] !is JsonValue.Str)||("provider_preference" in f&&f["provider_preference"] !is JsonValue.Str))
        val unsupported=malformed||requests.none{it in allowed}||(!usable&&preferences!=null)||provider !in setOf(null,"automatic","tido")||intent !in setOf(null,"automatic","data_saver","standard","lossless_preferred","hires_preferred")
        return PortableQualityPlan(if(tidoAvailable)requests.distinct().filter{it in allowed}.take(3)else emptyList(),unsupported,tidoAvailable)
    }
    /** Injected resolution only. Production Tido adapter currently has no typed retry classification. */
    fun <T> resolve(plan:PortableQualityPlan,attempt:(String)->Pair<T?,ResolutionFailure?>):QualityResolution<T> {
        val trace=mutableListOf<String>()
        for(request in plan.candidates.take(3).distinct()) {
            trace+=request;val (result,error)=attempt(request)
            if(result!=null){need(error==null);return QualityResolution(result,trace.toList(),null)}
            need(error!=null)
            if(error !in setOf(ResolutionFailure.FORMAT_UNAVAILABLE,ResolutionFailure.UNSUPPORTED_FORMAT))return QualityResolution(null,trace.toList(),error)
        }
        return QualityResolution(null,trace.toList(),ResolutionFailure.UNSUPPORTED_FORMAT)
    }
}
class QualityResolution<T>(val result:T?,val requests:List<String>,val error:ResolutionFailure?)
