package org.groovedl.server

import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class TransportTest {
    private fun client(block:(okhttp3.Request)->Response) = OkHttpClient.Builder().followRedirects(false)
        .followSslRedirects(false).retryOnConnectionFailure(false).cookieJar(CookieJar.NO_COOKIES)
        .addInterceptor { chain->block(chain.request()) }.build()
    private fun wire(req:okhttp3.Request,body:String,status:Int=200) = Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
        .code(status).message("Synthetic").header("Content-Type","application/json").header("Cache-Control","no-store").body(body.toResponseBody()).build()
    @Test fun realRequestConstructionNeverAddsOldAuthCookiesOrProviderHeaders() {
        val seen=mutableListOf<okhttp3.Request>()
        val issued=fixture("auth-security-v2.json").objectFields().required("success").objectFields().required("Issuance")
        val me=fixture("auth-security-v2.json").objectFields().required("success").objectFields().required("Me")
        val transport=HttpsServerTransport.synthetic(client {req->
            seen+=req
            wire(req,ExactJson.encode(if(req.url.encodedPath=="/api/v1/login")issued else me)).newBuilder()
                .header("Set-Cookie","groovedl_session="+"b".repeat(64)).build()
        })
        val api=ServerApi(origin,transport);val token=api.login(LoginInput("Example","  secret Ω password  ","Phone")).token
        api.me(token)
        assertNull(seen[0].header("Authorization"));assertNull(seen[0].header("Cookie"))
        assertEquals("Bearer "+"a".repeat(64),seen[1].header("Authorization"));assertNull(seen[1].header("Cookie"))
        seen.forEach {assertEquals("https",it.url.scheme);assertEquals("example.test",it.url.host);assertNull(it.header("X-Eclipse-Access"));assertNull(it.url.query)}
        val bytes=Buffer().also {seen[0].body!!.writeTo(it)}.readByteArray()
        assertEquals("  secret Ω password  ",ExactJson.parse(bytes).objectFields().string("password"))
    }
    @Test fun redirectsAreNeverFollowedAnd401IsNeverRetried() {
        for(location in listOf("https://example.test/api/v1/me","https://eclipsemusic.app/","http://example.test/")){
            var calls=0
            val api=ServerApi(origin,HttpsServerTransport.synthetic(client {req->calls++;wire(req,"{}",302).newBuilder().header("Location",location).build()}))
            rejected<ProtocolFailure>{api.me(BearerToken.parse("a".repeat(64)))};assertEquals(1,calls)
        }
        var calls=0
        val api=ServerApi(origin,HttpsServerTransport.synthetic(client {req->calls++;wire(req,ExactJson.encode(ExactJson.parse(failure(401).body)),401)}))
        rejected<ServerFailure>{api.me(BearerToken.parse("a".repeat(64)))};assertEquals(1,calls)
    }
    @Test fun malformedOversizedOrCacheableBodiesFailWithoutEcho() {
        val token=BearerToken.parse("a".repeat(64))
        for(mode in 0..4){
            val api=ServerApi(origin,HttpsServerTransport.synthetic(client {req->
                when(mode){
                    0->wire(req,"SENSITIVE_NOT_JSON")
                    1->wire(req,"{}").newBuilder().removeHeader("Cache-Control").build()
                    2->wire(req,"{}").newBuilder().header("Content-Type","text/html").build()
                    3->wire(req,"{}").newBuilder().addHeader("Cache-Control","no-store").build()
                    else->wire(req,"x".repeat(4*1024*1024+1))
                }
            }))
            val e=rejected<ProtocolFailure>{api.me(token)};assertFalse(e.toString().contains("SENSITIVE"))
        }
    }
    @Test fun networkExceptionsAreSanitizedAndNotRetried() {
        var calls=0
        val api=ServerApi(origin,HttpsServerTransport.synthetic(client {_->calls++;throw java.io.IOException("SENSITIVE_PROVIDER_TOKEN")}))
        val e=rejected<TransportFailure>{api.me(BearerToken.parse("a".repeat(64)))}
        assertNull(e.cause);assertFalse(e.toString().contains("SENSITIVE"));assertEquals(1,calls)
    }
}
