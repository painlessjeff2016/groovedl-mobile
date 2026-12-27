package org.groovedl.android

import okhttp3.Dns
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import java.net.*
import java.nio.file.Files
import java.security.KeyStore
import java.util.Collections
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.*

class PhaseGRoutingNetworkTest {
    @Test fun dnsRejectsUnknownHostAndMixedAnswersBeforeAnyConnection(){
        val host="pilot.synthetic-tail.ts.net";val route=PhaseGPrivatePolicy.Route("https://$host:9443","tailscale-node",listOf("100.64.12.34"));var calls=0
        var answers=listOf(InetAddress.getByName("100.64.12.34"))
        val dns=PhaseGPrivatePolicy.ReviewedDns(route,object:Dns{override fun lookup(hostname:String):List<InetAddress>{calls++;return answers}})
        assertEquals(answers,dns.lookup(host));assertEquals(1,calls)
        try{dns.lookup("other.synthetic-tail.ts.net");fail()}catch(_:IllegalArgumentException){};assertEquals(1,calls)
        for(ips in listOf(emptyList(),listOf("100.64.12.35"),listOf("100.64.12.34","8.8.8.8"))){
            answers=ips.map{InetAddress.getByName(it)};try{dns.lookup(host);fail()}catch(_:IllegalArgumentException){}
        }
    }
    @Test fun actualTlsMaintainsHostnameTrustAndRechecksDnsOnNextExchange(){
        val root=Files.createTempDirectory("g-node-synthetic-tls").toFile();val host="pilot.synthetic-tail.ts.net"
        try {
            val key=java.io.File(root,"synthetic.p12");val password="synthetic-only"
            val process=ProcessBuilder(System.getProperty("java.home")+"/bin/keytool","-genkeypair","-alias","test","-keyalg","RSA","-keysize","2048","-validity","1","-dname","CN=$host","-ext","SAN=dns:$host","-storetype","PKCS12","-keystore",key.path,"-storepass",password,"-keypass",password,"-noprompt").redirectErrorStream(true).start()
            process.inputStream.use{it.readBytes()};assertTrue(process.waitFor(30,TimeUnit.SECONDS));assertEquals(0,process.exitValue())
            val store=KeyStore.getInstance("PKCS12").apply{key.inputStream().use{load(it,password.toCharArray())}}
            val km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply{init(store,password.toCharArray())}
            val tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(store)}
            val trust=tm.trustManagers.filterIsInstance<X509TrustManager>().single();val ssl=SSLContext.getInstance("TLS").apply{init(km.keyManagers,arrayOf(trust),null)}
            (ssl.serverSocketFactory.createServerSocket(0,5,InetAddress.getByName("127.0.0.1")) as SSLServerSocket).use{server->
                val requests=Collections.synchronizedList(mutableListOf<String>());val connects=Collections.synchronizedList(mutableListOf<String>())
                val worker=Thread{
                    while(!server.isClosed){try{(server.accept() as SSLSocket).use{s->
                        s.soTimeout=3000;s.startHandshake();val reader=s.inputStream.bufferedReader();val first=reader.readLine()?:return@use
                        while(!reader.readLine().isNullOrEmpty()){};requests+=first
                        s.outputStream.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray());s.outputStream.flush()
                    }}catch(_:java.io.IOException){}}
                }.apply{isDaemon=true;start()}
                val bridge=object:SocketFactory(){
                    override fun createSocket():Socket=object:Socket(){override fun connect(endpoint:SocketAddress,timeout:Int){val ip=(endpoint as InetSocketAddress).address.hostAddress;require(ip=="100.64.12.34");connects+=ip;super.connect(InetSocketAddress("127.0.0.1",server.localPort),timeout)}}
                    override fun createSocket(h:String,p:Int):Socket=error("unused")
                    override fun createSocket(h:String,p:Int,l:InetAddress,lp:Int):Socket=error("unused")
                    override fun createSocket(h:InetAddress,p:Int):Socket=error("unused")
                    override fun createSocket(h:InetAddress,p:Int,l:InetAddress,lp:Int):Socket=error("unused")
                }
                var answer="100.64.12.34";var lookups=0
                val resolver=object:Dns{override fun lookup(hostname:String):List<InetAddress>{lookups++;return listOf(InetAddress.getByName(answer))}}
                val route=PhaseGPrivatePolicy.Route("https://$host:${server.localPort}","tailscale-node",listOf(answer))
                val base=PhaseGPrivatePolicy.client(route,resolver).newBuilder().socketFactory(bridge).build()
                val client=base.newBuilder().sslSocketFactory(ssl.socketFactory,trust).build()
                fun exchange(c:okhttp3.OkHttpClient,url:String=route.origin){c.newCall(Request.Builder().url(url+"/synthetic").build()).execute().use{assertEquals(200,it.code);it.body!!.string()}}
                try {
                    exchange(client);assertEquals(1,requests.size);assertEquals(1,lookups)
                    answer="100.64.12.35";try{exchange(client);fail("DNS drift admitted")}catch(_:IllegalArgumentException){}
                    assertEquals(2,lookups);assertEquals(1,connects.size);assertEquals(1,requests.size)
                    answer="100.64.12.34";try{exchange(base);fail("Unknown CA admitted")}catch(_:SSLException){};assertEquals(1,requests.size)
                    val other="wrong.synthetic-tail.ts.net";val wrongRoute=PhaseGPrivatePolicy.Route("https://$other:${server.localPort}","tailscale-node",listOf(answer))
                    val wrong=PhaseGPrivatePolicy.client(wrongRoute,resolver).newBuilder().socketFactory(bridge).sslSocketFactory(ssl.socketFactory,trust).build()
                    try{exchange(wrong,wrongRoute.origin);fail("Wrong hostname admitted")}catch(_:SSLException){};assertEquals(1,requests.size)
                }finally{client.connectionPool.evictAll();client.dispatcher.executorService.shutdownNow();base.dispatcher.executorService.shutdownNow();server.close();worker.join(5000)}
            }
        }finally{root.deleteRecursively()} // Only this method's newly-created synthetic certificate directory.
    }
}
