package org.groovedl.server

/** A captured immutable session. Implementations must fence final storage commit, not just dispatch. */
interface ResourceAccess {
    val partition:PartitionKey
    fun check()
    fun commit(block:()->Unit)
    /** Read within the caller-held local owner lease before entering the final vault fence. */
    fun commit(afterWait:()->Unit, block:()->Unit) { afterWait();commit(block) }
    fun freeze()
    /** Managed access reuses A's durable per-origin cooldown. Injected transports may model delay locally. */
    fun rateLimited(seconds:Long) {}
    fun exchangeD(route:PhaseDRoute,after:Long?,body:ByteArray?):ServerResponse = throw LiveSynchronizationDisabled()
    fun exchange(resource:Resource,path:String,method:String,body:ByteArray?):ServerResponse
}
class ResourceHttpFailure(val status:Int,val retrySeconds:Long?=null):Exception("Resource request rejected ($status).")

class ResourceAdapter(val resource:Resource,private val access:ResourceAccess,capabilities:Capabilities) {
    private val partition=access.partition
    init {resource.capabilities(capabilities)}
    private fun call(suffix:String,method:String="GET",body:ByteArray?=null):JsonValue {
        access.check();if(access.partition!=partition){access.freeze();throw ResourceReset()}
        return guardedResourceJson(access,partition,access.exchange(resource,"/api/v1/"+resource.path+suffix,method,body))
    }

    fun changes(after:Long):JournalPage {need(after>=0);return JournalPage.parse(resource,call("/changes?after=$after"),after)}
    fun list(after:Long):ResourceList {need(after>=0);return ResourceList.parse(resource,call("?after=$after"),after)}
    fun push(body:ByteArray,mutations:List<WireMutation>):List<MutationResult> {
        need(body.size<=resource.budget.requestBytes && mutations.size<=resource.budget.mutations && mutations.map{it.key}.distinct().size==mutations.size)
        for(m in mutations) {
            resource.identity(m.key,m.kind);need(m.baseRevision>=0)
            resource.metadata(m.key,m.kind,m.metadata,m.deleted,true)
            if(m.baseRevision==0L&&!m.deleted&&m.kind in setOf("profile","preferences"))PortableMetadata.author(m.metadata,m.kind=="profile")
        }
        // Ensure sent bytes are exactly the frozen intent, never mutable live rows.
        need(body.contentEquals(bytes(ExactJson.obj("changes" to JsonValue.Arr(mutations.map{it.json()})))))
        return MutationResult.parse(resource,call("/sync","POST",body),mutations)
    }
}

internal fun guardedResourceJson(access:ResourceAccess,pin:PartitionKey,r:ServerResponse):JsonValue {
        access.check()
        if(r.status==401){access.freeze();throw ResourceHttpFailure(401)}
        if(access.partition!=pin||r.one("X-GrooveDL-Deployment")!=pin.deployment||r.one("X-GrooveDL-Generation")!=pin.generation){access.freeze();throw ResourceReset()}
        need(r.body.size<=20971520&&r.one("Cache-Control")=="no-store"&&r.one("Content-Type")?.substringBefore(';')?.trim()?.lowercase()=="application/json")
        val v=ExactJson.parse(r.body,1_000_000,4096);access.check()
        if(r.status==200)return v
        val o=v.objectFields();val error=o.required("error").objectFields();keys(error,"code","message")
        val code=error.string("code");val message=error.string("message")
        if(r.status==409&&code in setOf("reset_required","account_changed")) {
            if(code=="reset_required"){keys(o,"error","dataset");DatasetIdentity.parse(o.required("dataset"))}else keys(o,"error")
            access.freeze();throw ResourceReset()
        }
        keys(o,"error")
        val expected=mapOf(400 to ("invalid_request" to "Invalid request."),403 to ("forbidden" to "Operation forbidden."),404 to ("not_found" to "Resource not found."),
            409 to ("conflict" to "Request conflicts with current state."),413 to ("body_too_large" to "Request body exceeds limit."),415 to ("unsupported_media_type" to "Expected JSON content type."),
            422 to ("invalid_json" to "Invalid JSON fields."),429 to ("rate_limited" to "Retry with bounded backoff."),507 to ("response_budget_exceeded" to "Response exceeds budget; split mutation batch. No mutations committed."))
        val pair=expected[r.status]?:if(r.status in 500..599)"internal_error" to "Synchronization request failed." else throw ProtocolFailure()
        need(code==pair.first&&message==pair.second)
        val retry=if(r.status==429)RetryAfter.seconds(r.one("Retry-After"))else null
        if(retry!=null)access.rateLimited(retry)
        throw ResourceHttpFailure(r.status,retry)
}
