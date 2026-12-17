package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test

class ContractTest {
    @Test fun largeArraysAndStrictNumberGrammarRetainRawTokens() {
        val numbers=listOf("0","-0","1","-12","1.2500","-0.0","1e0","1E+20","1e-20","9223372036854775807","9223372036854776000")
        val raw=(0 until 10000).joinToString(",","[","]"){numbers[it%numbers.size]}
        assertEquals(raw,ExactJson.encode(ExactJson.parse(raw)))
        for(bad in listOf("-","+1","00","-01",".1","1.","1e","1e+","1e-","1e--1","1.1.1","NaN","Infinity","١"))
            rejected<ProtocolFailure>{ExactJson.parse("[$bad]")}
    }
    private val shared = fixture("auth-security-v2.json").objectFields()
    @Test fun acceptedFixtureBytesMatchPinnedServer() {
        mapOf("auth-security-v2.json" to "d771ec677294e0c68805b5928a1d89aeb0e214ac62b253673c8d65349f8fa8e2",
            "capabilities-response.json" to "7b5ff2c674241ceae01ff13e8098f1137086262384011acce9f21630d67fdec8",
            "auth-security-v2.schema.json" to "c821f42f2c2c8c07d3a238358468b487d3f96ba7beadbdcce2815042cb51a5ff").forEach { (name, expected) ->
            val bytes=javaClass.classLoader!!.getResourceAsStream("contract/"+name)!!.use {it.readBytes()}
            assertEquals(expected,java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {"%02x".format(it)})
        }
    }
    @Test fun allSharedOrigins() {
        val rows = (shared.required("origins") as JsonValue.Arr).items
        assertEquals(16,rows.size)
        rows.forEach { row ->
            val c=row.objectFields();val expected=c.required("expected")
            if(expected===JsonValue.Null)rejected<InvalidOrigin>{ServerOrigin.parse(c.string("input"))}
            else assertEquals(c.string("input"),expected.string(),ServerOrigin.parse(c.string("input")).value)
        }
    }
    @Test fun originAmbiguityAndPlatformIdnaAreRejected() {
        listOf("https://0177.0.0.1","https://example.com:65536","https://example.com:0","https://example.com//",
            "https://faß.de","https://exa\u200bmple.com","https://example.com/%2f","https://example.com?#",
            "https://example.com:\t443").forEach { rejected<InvalidOrigin>{ServerOrigin.parse(it)} }
        assertEquals("https://127.0.0.1",ServerOrigin.parse("https://127.0.0.1:443/").value)
        assertEquals("https://[::1]",ServerOrigin.parse("https://[0:0:0:0:0:0:0:1]").value)
    }
    @Test fun all96SharedInt64Cases() {
        val rows=(shared.required("int64_responses") as JsonValue.Arr).items
        assertEquals(96,rows.size)
        rows.forEach { row ->
            val c=row.objectFields()
            val valid=try {
                val v=ExactJson.parse(c.string("raw"))
                when(c.string("schema")){
                    "Device" -> ServerDevice.parse(v)
                    "Devices" -> (v as JsonValue.Arr).items.forEach(ServerDevice::parse)
                    "Removed" -> v.objectFields().long("removed")
                    "RevokeOthers" -> v.objectFields().long("revoked")
                    else -> error("unknown fixture")
                };true
            }catch(_:ProtocolFailure){false}
            assertEquals(c.string("schema")+" "+c.string("raw"),c.bool("valid"),valid)
        }
    }
    @Test fun losslessOpaqueObjectsAndDuplicateDecodedNames() {
        val raw="""{"extension":{"$"""+"""serde_json::private::Number":"9007199254740993"},"n":1.00000000000000000001,"i":9223372036854775807}"""
        assertEquals(raw,ExactJson.encode(ExactJson.parse(raw)))
        assertTrue(ExactJson.parse(raw).objectFields().required("extension") is JsonValue.Obj)
        for(rawBad in listOf("""{"a":1,"\u0061":2}""","[1,]","01","1e","\"\\ud800\"","{\"x\":true} trailing")){
            rejected<ProtocolFailure>{ExactJson.parse(rawBad)}
        }
        rejected<ProtocolFailure>{ExactJson.parse(byteArrayOf(0xc3.toByte(),0x28))}
        rejected<ProtocolFailure>{ExactJson.parse("[".repeat(130)+"0"+"]".repeat(130))}
    }
    @Test fun allSharedRetryCasesAndSaturatingDeadline() {
        (shared.required("retry") as JsonValue.Arr).items.forEach {
            val c=it.objectFields();val v=c.required("input")
            assertEquals(c.string("seconds").toLong(),RetryAfter.seconds(if(v===JsonValue.Null)null else v.string()))
        }
        assertEquals(Long.MAX_VALUE,RetryAfter.seconds("9".repeat(1000)))
        assertEquals(Long.MAX_VALUE,RetryAfter.add(Long.MAX_VALUE,10))
        assertEquals(Long.MAX_VALUE,RetryAfter.deadline(100,Long.MAX_VALUE))
        assertEquals(301100L,RetryAfter.deadline(100,301))
    }
    @Test fun pinnedDiscoveryAndNoUnknownFallback() {
        val c=Capabilities.parse(fixture("capabilities-response.json"))
        assertEquals("0.4.5-draft",c.version);assertFalse(c.mobileReady)
        assertEquals(8388608,c.resources.getValue("library").metadataBytes)
        val old=fixture("capabilities-response.json").objectFields()
        rejected<UnsupportedContract>{Capabilities.parse(JsonValue.Obj(old+("contract_version" to ExactJson.text("future"))))}
        rejected<ProtocolFailure>{Capabilities.parse(JsonValue.Obj(old- "authentication"))}
    }
    @Test fun opaqueLoginIdsAndUuidRegistrationIds() {
        val cases=(shared.required("legacy_issuance") as? JsonValue.Arr)?.items.orEmpty()
        // The pinned accepted fixture includes the clarification.
        assertEquals(6,cases.size)
        cases.filter { it.objectFields().string("schema") in setOf("Issuance","RegistrationIssuance") }.forEach {
            val c=it.objectFields();val good=try{Issuance.parse(c.required("body"),c.string("schema")=="RegistrationIssuance");true}catch(_:ProtocolFailure){false}
            assertEquals(c.bool("valid"),good)
        }
    }
    @Test fun all37AuthResponseFixturesUseRealClientDtoAndErrors() {
        val cases=(shared.required("responses") as JsonValue.Arr).items
        assertEquals(37,cases.size)
        for(row in cases){
            val c=row.objectFields();val status=c.long("status").toInt();val path=c.string("path")
            val headers=c.required("headers").objectFields().mapValues { listOf(it.value.string()) }
            val transport=ServerTransport { response(c.required("body"),status,headers) }
            val api=ServerApi(origin,transport);val token=BearerToken.parse("a".repeat(64))
            val action:()->Unit={
                when(path){
                    "/api/v1/login"->api.login(input)
                    "/api/v1/register"->api.login(LoginInput("Example","synthetic-password","Phone","synthetic"))
                    "/api/v1/me"->api.me(token)
                    "/api/v1/devices"->api.devices(token)
                    "/api/v1/devices/{id}"->api.revoke(token,"synthetic-device")
                    "/api/v1/devices/revoke-others"->api.revokeOthers(token)
                    "/api/v1/devices/inactive"->api.clearInactive(token)
                    "/api/v1/logout"->api.logout(token)
                    else->error("unknown fixture")
                };Unit
            }
            if(status==200)action()else{
                val e=rejected<ServerFailure>(action);assertEquals(status,e.status)
                assertEquals(c.required("body").objectFields().required("error").objectFields().string("code"),e.code)
                if(status==429)assertEquals(300L,e.retrySeconds)
            }
        }
    }
    @Test fun passwordsRemainVerbatimAndNeverAppearInObjectDiagnostics() {
        val value=LoginInput("Example","  secret Ω password  ","Phone")
        assertEquals("  secret Ω password  ",value.json().objectFields().string("password"))
        assertFalse(value.toString().contains("password  "))
        assertFalse(BearerToken.parse("a".repeat(64)).toString().contains("a".repeat(64)))
        rejected<InputFailure>{LoginInput("Example","é".repeat(129),"Phone").json()}
        rejected<InputFailure>{LoginInput("Example","synthetic-password","\u205f").json()}
        rejected<InputFailure>{LoginInput("Example","synthetic-password\uD800","Phone").json()}
    }
}
