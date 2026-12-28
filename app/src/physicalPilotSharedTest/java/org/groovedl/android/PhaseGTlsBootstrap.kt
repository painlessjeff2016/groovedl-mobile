package org.groovedl.android

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** Credential-free probe. Test-only; never opens music storage or a credential vault. */
internal object PhaseGTlsBootstrap {
    val fields=setOf("origin","routing","deployment","generation","user","max_seconds","deadline_elapsed_ms","plan_sha256")
    fun validate(cfg:JSONObject) {
        require(cfg.keys().asSequence().toSet()==fields)
        require(cfg.get("user") is Int&&cfg.getInt("user")>=0)
        require(cfg.get("max_seconds") is Int&&cfg.getInt("max_seconds") in 30..120)
        require((cfg.get("deadline_elapsed_ms") is Long||cfg.get("deadline_elapsed_ms") is Int)&&cfg.getLong("deadline_elapsed_ms")>0&&cfg.getLong("deadline_elapsed_ms")<=Long.MAX_VALUE/1000000)
        require(cfg.getString("plan_sha256").matches(Regex("[a-f0-9]{64}")))
        val uuid=Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
        require(cfg.getString("deployment").matches(uuid)&&cfg.getString("generation").matches(uuid))
        require(PhaseGPrivatePolicy.fromJson(cfg.getString("origin"),cfg.getJSONObject("routing")).mode=="tailscale-node")
    }
    fun probe(cfg:JSONObject):JSONObject {
        validate(cfg)
        val route=PhaseGPrivatePolicy.fromJson(cfg.getString("origin"),cfg.getJSONObject("routing"))
        return exchange(cfg,PhaseGPrivatePolicy.client(route),android.os.SystemClock::elapsedRealtimeNanos){
            route.requireAnswers(route.host,InetAddress.getAllByName(route.host).toList())
        }
    }
    // Internal seam used only by synthetic JVM TLS tests; production probe supplies default trust.
    fun exchange(cfg:JSONObject,client:OkHttpClient,clock:()->Long,checkDns:()->Unit):JSONObject {
        validate(cfg)
        require(!client.followRedirects&&!client.followSslRedirects&&!client.retryOnConnectionFailure)
        val started=clock();val deadline=cfg.getLong("deadline_elapsed_ms")*1000000
        require(deadline>started&&deadline-started<=TimeUnit.SECONDS.toNanos(cfg.getInt("max_seconds").toLong()))
        var transmissions=0;val paths=mutableSetOf<String>()
        val bounded=client.newBuilder().addNetworkInterceptor { chain ->
            require(++transmissions<=2&&clock()<deadline)
            val request=chain.request()
            require(request.url.toString()==cfg.getString("origin")+request.url.encodedPath)
            require(request.url.encodedPath in setOf("/api/v1/dataset","/api/v1/capabilities")&&paths.add(request.url.encodedPath))
            require(request.method=="GET"&&request.header("Authorization")==null&&request.header("Cookie")==null)
            chain.proceed(request)
        }.build()
        try {
            fun get(path:String):JSONObject {
                require(clock()<deadline);checkDns()
                val call=bounded.newCall(Request.Builder().url(cfg.getString("origin")+path).header("Cache-Control","no-store").build())
                call.timeout().timeout((deadline-clock()).also{require(it>0)},TimeUnit.NANOSECONDS)
                call.execute().use { response ->
                    require(response.code==200&&response.header("Cache-Control")?.split(',')?.any{it.trim().equals("no-store",true)}==true)
                    require(response.header("Content-Type")?.substringBefore(';')?.trim()?.equals("application/json",true)==true)
                    if(path=="/api/v1/dataset")require(response.headers.values("X-GrooveDL-Deployment")==listOf(cfg.getString("deployment")))
                    if(path=="/api/v1/dataset")require(response.headers.values("X-GrooveDL-Generation")==listOf(cfg.getString("generation")))
                    val body=response.body?:error("Missing protocol body")
                    val source=body.source();val buffer=okio.Buffer()
                    while(true){val n=source.read(buffer,minOf(8192L,1048577L-buffer.size));if(n<0)break;require(buffer.size<=1048576);require(clock()<deadline)}
                    val raw=buffer.readUtf8();org.groovedl.server.ExactJson.parse(raw.toByteArray())
                    return JSONObject(raw)
                }
            }
            val dataset=get("/api/v1/dataset")
            require(dataset.keys().asSequence().toSet()==setOf("deployment_id","generation"))
            require(dataset.getString("deployment_id")==cfg.getString("deployment")&&dataset.getString("generation")==cfg.getString("generation"))
            val caps=get("/api/v1/capabilities")
            require(caps.getString("server_version")=="0.8.9-alpha.6"&&caps.getString("contract_version")=="0.4.5-draft")
            require(caps.get("mobile_sync_ready")==false&&clock()<deadline&&transmissions==2)
            return JSONObject().put("schema",1).put("result","PASS").put("plan_sha256",cfg.getString("plan_sha256"))
                .put("default_android_tls",true).put("requests",2).put("credentials_sent",false).put("music_data_writes",false)
        } finally {bounded.connectionPool.evictAll();bounded.dispatcher.executorService.shutdownNow()}
    }
}
