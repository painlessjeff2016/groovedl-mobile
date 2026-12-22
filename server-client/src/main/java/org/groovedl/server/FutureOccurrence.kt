package org.groovedl.server

class FutureOccurrence internal constructor(val occurrence:String,val source:MediaRef,val target:MediaRef,val mappingRevision:Long,val providerEpoch:String) {
    override fun toString()="[future occurrence; catalogue check is not stream authorization]"
}
/** A policy result only; cannot open streams, mutate queues or retarget current audio. */
class FutureOccurrenceResolver(private val mappings:MappingEngine,private val catalogue:MappingCatalogue) {
    fun resolve(occurrence:String,source:MediaRef,query:String):FutureOccurrence {
        need(occurrence.isNotEmpty()&&occurrence.toByteArray().size<=256&&query.length in 1..300&&query!=source.id)
        val mapping=mappings.current(source)?.takeIf{it.target!=null}?:throw ResourceStopped()
        val epoch=catalogue.epoch
        val found=catalogue.search(query).take(100).any{it.ref==mapping.target}
        return catalogue.withLease {
            need(found&&epoch==catalogue.epoch)
            val current=mappings.current(source)
            need(current!=null&&current.revision==mapping.revision&&current.target==mapping.target)
            FutureOccurrence(occurrence,source,mapping.target!!,mapping.revision,epoch)
        }
    }
}
