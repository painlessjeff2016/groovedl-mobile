package org.groovedl.server

import okhttp3.CookieJar
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

/** Actual loopback TLS, with an ephemeral test certificate; no installed server or real secrets. */
class TlsTest {
    @Test fun normalTrustAndHostnameChecksPrecedeBearerTransmission() {
        val root=Files.createTempDirectory("groovedl-synthetic-tls").toFile()
        val password="synthetic-test-only".toCharArray()
        val executor=Executors.newSingleThreadExecutor()
        try {
            val store=java.io.File(root,"test.p12")
            val process=ProcessBuilder(requireNotNull(System.getProperty("java.home"))+"/bin/keytool","-genkeypair","-alias","test",
                "-keyalg","RSA","-keysize","2048","-validity","1","-dname","CN=localhost",
                "-ext","SAN=dns:localhost","-storetype","PKCS12","-keystore",store.path,
                "-storepass",String(password),"-keypass",String(password),"-noprompt").redirectErrorStream(true).start()
            process.inputStream.use { it.readBytes() };assertTrue(process.waitFor(30,TimeUnit.SECONDS));assertEquals(0,process.exitValue())
            val ks=KeyStore.getInstance("PKCS12").apply {store.inputStream().use {load(it,password)}}
            val km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {init(ks,password)}
            val serverContext=SSLContext.getInstance("TLS").apply {init(km.keyManagers,null,null)}
            val tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {init(ks)}
            val trust=tm.trustManagers.filterIsInstance<X509TrustManager>().single()
            val clientContext=SSLContext.getInstance("TLS").apply {init(null,arrayOf(trust),null)}
            val trusted=HttpsServerTransport.synthetic(OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).cookieJar(CookieJar.NO_COOKIES)
                .sslSocketFactory(clientContext.socketFactory,trust).build())
            (serverContext.serverSocketFactory.createServerSocket(0,5,InetAddress.getByName("127.0.0.1")) as SSLServerSocket).use { server->
                server.soTimeout=10000
                val requests=java.util.Collections.synchronizedList(mutableListOf<String>())
                val done=executor.submit {
                    repeat(3) {
                        (server.accept() as SSLSocket).use { socket->
                            socket.soTimeout=5000
                            try {
                                socket.startHandshake()
                                val reader=socket.inputStream.bufferedReader(Charsets.US_ASCII)
                                val lines=mutableListOf<String>()
                                while(true){val line=reader.readLine()?:break;if(line.isEmpty())break;lines+=line}
                                if(lines.isNotEmpty()) {
                                    requests+=lines.joinToString("\n")
                                    val body=ExactJson.encode(fixture("auth-security-v2.json").objectFields().required("success").objectFields().required("Me")).toByteArray()
                                    socket.outputStream.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nCache-Control: no-store\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
                                    socket.outputStream.write(body);socket.outputStream.flush()
                                }
                            } catch(_:java.io.IOException) { /* Untrusted certificate or wrong hostname. */ }
                        }
                    }
                }
                val token=BearerToken.parse("a".repeat(64))
                val localhost=ServerOrigin.parse("https://localhost:${server.localPort}")
                rejected<TransportFailure>{ServerApi(localhost,HttpsServerTransport()).me(token)}
                rejected<TransportFailure>{ServerApi(ServerOrigin.parse("https://127.0.0.1:${server.localPort}"),trusted).me(token)}
                ServerApi(localhost,trusted).me(token)
                done.get(20,TimeUnit.SECONDS)
                assertEquals(1,requests.size);assertTrue(requests.single().contains("Authorization: Bearer "+"a".repeat(64)))
            }
        } finally {executor.shutdownNow();password.fill('\u0000');root.deleteRecursively()}
    }
}
