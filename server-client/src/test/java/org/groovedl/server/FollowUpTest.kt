package org.groovedl.server

import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

class FollowUpTest {
    @Test fun actual503ZeroFollowUpNeverRetransmitsCredentialsOrMutations() {
        val root=Files.createTempDirectory("groovedl-followup-tls").toFile()
        val pool=Executors.newSingleThreadExecutor()
        try {
            val file=java.io.File(root,"test.p12");val password="synthetic-only"
            val process=ProcessBuilder(requireNotNull(System.getProperty("java.home"))+"/bin/keytool","-genkeypair",
                "-alias","test","-keyalg","RSA","-keysize","2048","-validity","1","-dname","CN=localhost",
                "-ext","SAN=dns:localhost","-storetype","PKCS12","-keystore",file.path,"-storepass",password,
                "-keypass",password,"-noprompt").redirectErrorStream(true).start()
            process.inputStream.use {it.readBytes()};assertTrue(process.waitFor(30,TimeUnit.SECONDS));assertEquals(0,process.exitValue())
            val ks=KeyStore.getInstance("PKCS12").apply {file.inputStream().use {load(it,password.toCharArray())}}
            val km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {init(ks,password.toCharArray())}
            val tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {init(ks)}
            val trust=tm.trustManagers.filterIsInstance<X509TrustManager>().single()
            val ssl=SSLContext.getInstance("TLS").apply {init(km.keyManagers,arrayOf(trust),null)}
            val client=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .cookieJar(CookieJar.NO_COOKIES).sslSocketFactory(ssl.socketFactory,trust).build()
            // First demonstrate the real 4.12 behavior with an ordinary repeatable POST body.
            // Then exercise the SDK through the same actual TLS server (no interceptors/fake responses).
            for(mode in listOf("control","login","register","logout","revoke","revokeOthers","cleanup","me","resourceGET","resourcePOST","mappingGET","historyGET")) {
                (ssl.serverSocketFactory.createServerSocket(0,5,InetAddress.getByName("127.0.0.1")) as SSLServerSocket).use {server->
                    server.soTimeout=1500
                    val requests=java.util.Collections.synchronizedList(mutableListOf<Pair<String,String>>())
                    val done=pool.submit {
                        while(true) {
                            val socket=try{server.accept() as SSLSocket}catch(_:SocketTimeoutException){break}
                            socket.use {
                                socket.soTimeout=5000;socket.startHandshake()
                                val input=socket.inputStream
                                fun line():String? {val out=java.io.ByteArrayOutputStream();while(true){val b=input.read();if(b<0)return null;if(b==10)break;out.write(b)};return out.toString("US-ASCII").trimEnd('\r')}
                                // A rejected follow-up may establish TLS, but must send no HTTP bytes.
                                val first=line()?:return@use;val headers=mutableMapOf<String,String>()
                                while(true){val l=checkNotNull(line());if(l.isEmpty())break;headers[l.substringBefore(':').lowercase()]=l.substringAfter(':').trim()}
                                val body=ByteArray(headers["content-length"]?.toInt()?:0)
                                var at=0;while(at<body.size){val n=input.read(body,at,body.size-at);check(n>0);at+=n}
                                requests+=first to body.toString(Charsets.UTF_8)
                                val status=if(requests.size==1)503 else 200
                                val response="{}"
                                socket.outputStream.write(("HTTP/1.1 $status Synthetic\r\nContent-Type: application/json\r\nCache-Control: no-store\r\nRetry-After: 0\r\nContent-Length: 2\r\nConnection: close\r\n\r\n"+response).toByteArray())
                                socket.outputStream.flush()
                            }
                        }
                    }
                    val origin=ServerOrigin.parse("https://localhost:${server.localPort}")
                    if(mode=="control") {
                        client.newCall(Request.Builder().url(origin.value+"/api/v1/login").post("synthetic-password".toRequestBody()).build()).execute().use {assertEquals(200,it.code)}
                    } else {
                        val api=ServerApi(origin,HttpsServerTransport.synthetic(client));val token=BearerToken.parse("a".repeat(64))
                        if(mode=="resourcePOST") {
                            val result=HttpsServerTransport.synthetic(client).execute(ServerRequest(origin,"POST","/api/v1/favourites/sync",
                                mapOf("Authorization" to "Bearer "+token.value),"{\"changes\":[]}".toByteArray(),20971520))
                            assertEquals(503,result.status) // One-shot body prevents follow-up before a guard rejection is needed.
                        }else rejected<ProtocolFailure> {
                            when(mode){
                                "login"->api.login(input)
                                "register"->api.login(LoginInput("Example","synthetic-password","Phone","synthetic-invitation"))
                                "logout"->api.logout(token)
                                "revoke"->api.revoke(token,"synthetic-device")
                                "revokeOthers"->api.revokeOthers(token)
                                "cleanup"->api.clearInactive(token)
                                "me"->api.me(token)
                                "resourceGET","resourcePOST","mappingGET","historyGET"->HttpsServerTransport.synthetic(client).execute(ServerRequest(origin,
                                    if(mode=="resourcePOST")"POST"else"GET",when(mode){"mappingGET"->"/api/v1/media/mappings/changes?after=0";"historyGET"->"/api/v1/history/changes?after=0";"resourceGET"->"/api/v1/favourites/changes?after=0";else->"/api/v1/favourites/sync"},
                                    mapOf("Authorization" to "Bearer "+token.value),if(mode=="resourcePOST")"{\"changes\":[]}".toByteArray()else null,20971520))
                            }
                        }
                    }
                    done.get(15,TimeUnit.SECONDS)
                    assertEquals(mode,if(mode=="control")2 else 1,requests.size)
                    if(mode in listOf("login","register")) {
                        assertEquals("synthetic-password",ExactJson.parse(requests.single().second).objectFields().string("password"))
                        assertEquals(1,requests.count {it.second.contains("synthetic-password")})
                    }
                }
            }
        }finally {pool.shutdownNow();root.deleteRecursively()}
    }
    @Test fun unpinnedQueryPathsAreRejectedBeforeNetwork() {
        val transport=HttpsServerTransport();val origin=ServerOrigin.parse("https://example.invalid")
        for(path in listOf("/api/v1/history/changes?after=-1","/api/v1/history/changes?after=00","/api/v1/history/changes?after=0&after=1","/api/v1/media/mappings/changes?after=0&q=x","/api/v1/login?after=0","/api/v1/history?after=0","/api/v1/media/mappings/changes?after=%30")) {
            rejected<IllegalArgumentException>{transport.execute(ServerRequest(origin,"GET",path,emptyMap(),null))}
        }
    }

}
