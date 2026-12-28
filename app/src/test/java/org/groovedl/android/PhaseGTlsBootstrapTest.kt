package org.groovedl.android

import okhttp3.Dns
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.*
import java.nio.file.Files
import java.security.KeyStore
import java.util.Collections
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.*

class PhaseGTlsBootstrapTest {
    private fun config(origin:String)=JSONObject().put("origin",origin).put("routing",JSONObject().put("mode","tailscale-node").put("addresses",org.json.JSONArray(listOf("100.64.12.34"))))
        .put("deployment","00000000-0000-4000-8000-000000000010").put("generation","00000000-0000-4000-8000-000000000011")
        .put("user",0).put("max_seconds",30).put("deadline_elapsed_ms",System.nanoTime()/1000000+30000).put("plan_sha256","a".repeat(64))
    @Test fun onlyPublicIdentityFieldsAreAdmitted(){
        val cfg=config("https://pilot.synthetic-tail.ts.net:9443");PhaseGTlsBootstrap.validate(cfg)
        for(key in listOf("password","token","account","username","manual_scope")){
            try{PhaseGTlsBootstrap.validate(JSONObject(cfg.toString()).put(key,"synthetic"));fail()}catch(_:IllegalArgumentException){}
        }
        for(value in listOf(true,29,121,"30")){
            try{PhaseGTlsBootstrap.validate(JSONObject(cfg.toString()).put("max_seconds",value));fail()}catch(_:IllegalArgumentException){}
        }
    }
    @Test fun actualSyntheticTlsScopeIdentityHeadersBudgetAndFollowupRegressions(){
        val root=Files.createTempDirectory("g-bootstrap-synthetic-tls").toFile();val host="pilot.synthetic-tail.ts.net"
        try {
            val key=java.io.File(root,"synthetic.p12");val password="synthetic-only"
            val process=ProcessBuilder(System.getProperty("java.home")+"/bin/keytool","-genkeypair","-alias","test","-keyalg","RSA","-keysize","2048","-validity","1","-dname","CN=$host","-ext","SAN=dns:$host","-storetype","PKCS12","-keystore",key.path,"-storepass",password,"-keypass",password,"-noprompt").redirectErrorStream(true).start()
            process.inputStream.use{it.readBytes()};assertTrue(process.waitFor(30,TimeUnit.SECONDS));assertEquals(0,process.exitValue())
            val store=KeyStore.getInstance("PKCS12").apply{key.inputStream().use{load(it,password.toCharArray())}}
            val km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply{init(store,password.toCharArray())}
            val tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(store)}
            val trust=tm.trustManagers.filterIsInstance<X509TrustManager>().single();val ssl=SSLContext.getInstance("TLS").apply{init(km.keyManagers,arrayOf(trust),null)}
            val server=com.sun.net.httpserver.HttpsServer.create(InetSocketAddress("127.0.0.1",0),0)
            server.httpsConfigurator=com.sun.net.httpserver.HttpsConfigurator(ssl)
            var mode="pass";val requests=Collections.synchronizedList(mutableListOf<String>())
            server.createContext("/"){exchange->
                val path=exchange.requestURI.path;requests+=path
                assertNull(exchange.requestHeaders.getFirst("Authorization"));assertNull(exchange.requestHeaders.getFirst("Cookie"));assertEquals("GET",exchange.requestMethod)
                val dataset=path=="/api/v1/dataset"
                val body=when{
                    mode=="oversized"->" ".repeat(1048577)
                    dataset->"{\"deployment_id\":\"00000000-0000-4000-8000-000000000010\",\"generation\":\"00000000-0000-4000-8000-000000000011\"}"
                    else->"{\"server_version\":\"0.8.9-alpha.6\",\"contract_version\":\"0.4.5-draft\",\"mobile_sync_ready\":${if(mode=="ready")"true" else "false"}}"
                }.let{if(mode=="wrong-identity")it.replace("000000000011","000000000012")else it}
                exchange.responseHeaders.set("Content-Type","application/json")
                if(mode!="cache")exchange.responseHeaders.set("Cache-Control","no-store")
                if(dataset){exchange.responseHeaders.set("X-GrooveDL-Deployment","00000000-0000-4000-8000-000000000010");exchange.responseHeaders.set("X-GrooveDL-Generation",if(mode=="header")"wrong" else "00000000-0000-4000-8000-000000000011")}
                val status=when(mode){"redirect"->302;"retry"->503;else->200}
                exchange.responseHeaders.set("Location","https://other.synthetic-tail.ts.net/");exchange.responseHeaders.set("Retry-After","0")
                try{val bytes=body.toByteArray();exchange.sendResponseHeaders(status,bytes.size.toLong());exchange.responseBody.use{it.write(bytes)}}catch(_:java.io.IOException){}finally{exchange.close()}
            };server.start()
            val bridge=object:SocketFactory(){
                override fun createSocket():Socket=object:Socket(){override fun connect(endpoint:SocketAddress,timeout:Int){require((endpoint as InetSocketAddress).address.hostAddress=="100.64.12.34");super.connect(InetSocketAddress("127.0.0.1",server.address.port),timeout)}}
                override fun createSocket(h:String,p:Int):Socket=error("unused")
                override fun createSocket(h:String,p:Int,l:InetAddress,lp:Int):Socket=error("unused")
                override fun createSocket(h:InetAddress,p:Int):Socket=error("unused")
                override fun createSocket(h:InetAddress,p:Int,l:InetAddress,lp:Int):Socket=error("unused")
            }
            try {
                val cfg=config("https://$host:${server.address.port}");var answer=listOf(InetAddress.getByName("100.64.12.34"))
                val resolver=object:Dns{override fun lookup(hostname:String)=answer}
                val route=PhaseGPrivatePolicy.fromJson(cfg.getString("origin"),cfg.getJSONObject("routing"))
                fun run(trusted:Boolean=true,clock:()->Long=System::nanoTime,check:()->Unit={}):JSONObject {
                    val builder=PhaseGPrivatePolicy.client(route,resolver).newBuilder().socketFactory(bridge)
                    if(trusted)builder.sslSocketFactory(ssl.socketFactory,trust)
                    cfg.put("deadline_elapsed_ms",clock()/1000000+30000)
                    return PhaseGTlsBootstrap.exchange(cfg,builder.build(),clock,check)
                }
                val receipt=run();assertEquals("PASS",receipt.getString("result"));assertEquals(listOf("/api/v1/dataset","/api/v1/capabilities"),requests.toList());assertFalse(receipt.getBoolean("credentials_sent"))
                for(value in listOf("redirect","retry","wrong-identity","header","cache","ready","oversized")){
                    mode=value;requests.clear()
                    try{run();fail("Admitted $value")}catch(_:IllegalArgumentException){}
                    assertEquals(if(value=="ready")2 else 1,requests.size)
                }
                mode="pass";requests.clear()
                try{run(false);fail("Untrusted synthetic CA admitted")}catch(_:SSLException){};assertTrue(requests.isEmpty())
                for(ips in listOf(emptyList(),listOf(InetAddress.getByName("100.64.12.35")),listOf(InetAddress.getByName("100.64.12.34"),InetAddress.getByName("8.8.8.8")))){
                    answer=ips;try{run();fail("Unreviewed DNS admitted")}catch(_:IllegalArgumentException){};assertTrue(requests.isEmpty())
                }
                answer=listOf(InetAddress.getByName("100.64.12.34"));var now=0L
                try{run(clock={now},check={now=TimeUnit.SECONDS.toNanos(31)});fail("Expired probe admitted")}catch(_:IllegalArgumentException){};assertTrue(requests.isEmpty())
                var checks=0;requests.clear()
                try{run(check={if(++checks==2)error("synthetic DNS drift")});fail()}catch(_:IllegalStateException){};assertEquals(1,requests.size)
            } finally {server.stop(0)}
        }finally{root.deleteRecursively()} // Only the test-created synthetic certificate directory.
    }
}
