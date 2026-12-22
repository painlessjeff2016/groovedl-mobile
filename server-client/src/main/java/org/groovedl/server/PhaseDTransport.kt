package org.groovedl.server

/** Closed route set. No arbitrary URLs, credential routing, live factory or scheduler. */
enum class PhaseDRoute(val path:String,val method:String,val limit:Int,val accountAssertion:Boolean=false) {
    MAPPING_SET("/api/v1/media/mappings/set","POST",131072),
    MAPPING_LOOKUP("/api/v1/media/mappings/lookup","POST",131072),
    MAPPING_CHANGES("/api/v1/media/mappings/changes","GET",0),
    HISTORY_APPEND("/api/v1/history/append","POST",262144),
    HISTORY_DELETE("/api/v1/history/delete","POST",262144),
    HISTORY_CHANGES("/api/v1/history/changes","GET",0),
    SANITIZE("/api/v1/taste/sanitize","POST",4096,true),
    EXPORT("/api/v1/export","GET",0,true)
}
internal class PhaseDContract(c:Capabilities) {
    init {
        Resource.entries.forEach{it.capabilities(c)};need(!c.mobileReady)
        need(listOf("provider_identity","listening_history","explicit_legacy_conversion").all{c.features[it]==true})
        fun expected(k:String,raw:String) {
            val actual=c.extensions[k]?:throw UnsupportedContract()
            val fields=actual.objectFields()
            for(name in listOf("schema_version","lookup_limit","page","request_bytes","qualification_version","batch","sanitize_request_bytes","personal_export_version"))fields[name]?.let{ExactJson.int64(it,true)}
            fields["supported_qualification_versions"]?.let{array(it).forEach{n->ExactJson.int64(n,true)}}
            need(StructuralJson.equal(actual,ExactJson.parse(raw)))
        }
        expected("media_identity","""{"schema_version":1,"mapping_states":["unmapped","user_confirmed"],"verified_mapping_supported":false,"automatic_matching":false,"lookup_limit":200,"page":200,"request_bytes":131072}""")
        expected("listening_history","""{"schema_version":2,"qualification_version":2,"batch":100,"page":200,"request_bytes":262144,"retention":"until_explicit_deletion","timestamp_unit":"unix_ms","supported_qualification_versions":[1,2],"provenance":["measured","legacy_qualified"]}""")
        expected("taste_preferences","""{"schema_version":1,"sanitize_endpoint":"/api/v1/taste/sanitize","sanitize_request_bytes":4096,"personal_export_version":2,"quarantine_marker":true,"account_assertion_required":true}""")
    }
}
internal class PhaseDApi(private val access:ResourceAccess,c:Capabilities) {
    private val pin=access.partition
    init {PhaseDContract(c)}
    fun call(route:PhaseDRoute,value:JsonValue?=null,after:Long?=null):JsonValue {
        access.check();need(access.partition==pin)
        need((route.method=="POST")== (value!=null))
        val body=value?.let(::bytes);need(body==null||body.size<=route.limit)
        need((route in setOf(PhaseDRoute.MAPPING_CHANGES,PhaseDRoute.HISTORY_CHANGES))==(after!=null))
        if(after!=null)need(after>=0)
        val response=access.exchangeD(route,after,body)
        return guardedResourceJson(access,pin,response)
    }
}
