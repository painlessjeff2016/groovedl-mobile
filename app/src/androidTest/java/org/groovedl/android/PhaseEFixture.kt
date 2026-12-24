package org.groovedl.android

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.groovedl.server.*
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Instrumentation-only composition: ephemeral CA, fixed local TLS proxy, no release entrypoint. */
internal class PhaseEFixture(private val phaseF:Boolean=false) {
    val base=InstrumentationRegistry.getInstrumentation().targetContext
    private val root=File(base.noBackupFilesDir,"phase-e")
    private val cfg=JSONObject(File(root,"config.json").readText())
    val origin=ServerOrigin.parse(cfg.getString(if(phaseF)"fOrigin"else"origin"));val other=ServerOrigin.parse(cfg.getString(if(phaseF)"fOtherOrigin"else"otherOrigin"))
    private val serverOffset=if(phaseF)2 else 0
    val password=cfg.getString("password")
    init {
        check(InstrumentationRegistry.getArguments().getString("phaseEFixture")=="confirmed")
        check(origin.value=="https://localhost:"+(18443+serverOffset)&&other.value=="https://localhost:"+(18444+serverOffset))
    }
    val http:OkHttpClient
    val transport:ServerTransport
    init {
        val cert=CertificateFactory.getInstance("X.509").generateCertificate(cfg.getString("ca").byteInputStream())
        val ks=KeyStore.getInstance(KeyStore.getDefaultType()).apply{load(null);setCertificateEntry("phase-e-only",cert)}
        val tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(ks)}.trustManagers.filterIsInstance<X509TrustManager>().single()
        val tls=SSLContext.getInstance("TLS").apply{init(null,arrayOf(tm),null)}
        http=OkHttpClient.Builder().sslSocketFactory(tls.socketFactory,tm).cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).readTimeout(25,TimeUnit.SECONDS).build()
        // Uses the existing private injected-client seam; reflection stays solely in test APK.
        val constructor=HttpsServerTransport::class.java.getDeclaredConstructor(OkHttpClient::class.java).apply{isAccessible=true}
        transport=constructor.newInstance(http)
    }
    fun command(action:String,args:JSONObject=JSONObject()):JSONObject {
        val payload=JSONObject(args.toString()).put("server",args.optInt("server",0)+serverOffset)
        val r=Request.Builder().url(origin.value+"/_phase_e/"+action).header("X-Phase-E-Nonce",cfg.getString("nonce"))
            .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(r).execute().use{check(it.code==200){"Disposable fixture control failed"};return JSONObject(it.body!!.string())}
    }
    fun context(name:String):Context {
        check(Regex("[a-zA-Z0-9_-]+" ).matches(name));val f=File(root,name).apply{mkdirs()}
        return object:ContextWrapper(base) {
            override fun getNoBackupFilesDir()=f
            override fun getFilesDir()=File(f,"files").apply{mkdirs()}
            override fun getDataDir()=f
            override fun getSharedPreferences(n:String,m:Int)=base.getSharedPreferences("phase-e-$name-$n",m)
        }
    }
    fun client(name:String,user:String?=null,register:Boolean=true,target:ServerOrigin=origin):Client {
        val c=context(name);val storage=AndroidServerStorage(c);val m=ServerSessionManager(storage.vault,transport)
        val username=user?:"E_"+UUID.randomUUID().toString().replace("-","")
        val deployment=m.discover(target).dataset.deployment
        val invite=if(register)command("invite",JSONObject().put("server",if(target==origin)0 else 1)).getString("invitation")else null
        m.login(target,deployment,true,LoginInput(username,password,"phase-e-$name",invite))
        return Client(c,storage,m,username,target)
    }
    fun resume(name:String,target:ServerOrigin=origin):Client {
        val c=context(name);val s=AndroidServerStorage(c);val m=ServerSessionManager(s.vault,transport)
        check(m.state.phase==AuthPhase.FROZEN);m.activateStored(target,m.discover(target).dataset.deployment,true)
        return Client(c,s,m,m.verifySession().username,target)
    }
    inner class Client(val context:Context,val storage:AndroidServerStorage,val manager:ServerSessionManager,val user:String,val target:ServerOrigin):AutoCloseable {
        val caps=manager.discover(target).capabilities
        val access=ServerSessionManager::class.java.declaredMethods.single{it.name.startsWith("isolatedResourceAccess")}.apply{isAccessible=true}.invoke(manager) as ResourceAccess
        val resources=SQLiteResourceStorage(context)
        var clock=System.currentTimeMillis()/1000
        val engine=ResourceEngine(access,resources,caps,{clock}){1}
        val mappings=MappingEngine(access,resources,caps,{clock}){1}
        val history=HistoryEngine(access,resources,caps)
        val partition get()=access.partition
        fun bootstrap(){
            // Explicit bounded test-step polling. Engine.bootstrap alone intentionally skips completed feeds.
            for(resource in Resource.entries){var done=false;repeat(100){if(!done)done=engine.pullPage(resource)};check(done)}
            check(engine.bootstrapComplete());var done=false;repeat(100){if(!done)done=mappings.pullPage()};check(done)
            done=false;repeat(100){if(!done)done=history.pullPage()};check(done)
        }
        override fun close(){resources.close()}
    }
    data class Reply(val code:Int,val value:JsonValue?,val text:String,val headers:Map<String,List<String>>)
    fun raw(method:String,path:String,body:String?=null,headers:List<Pair<String,String>> = emptyList(),target:ServerOrigin=origin):Reply {
        val builder=Request.Builder().url(target.value+path)
        for((k,v) in headers)builder.addHeader(k,v)
        builder.method(method,if(method in setOf("POST","DELETE","PUT")) (body?:"").toRequestBody(if(body==null)null else"application/json".toMediaType())else null)
        http.newCall(builder.build()).execute().use{r->val text=r.body?.string().orEmpty();return Reply(r.code,runCatching{ExactJson.parse(text)}.getOrNull(),text,r.headers.toMultimap())}
    }
    fun bearerHeaders(partition:PartitionKey):List<Pair<String,String>> = listOf("Authorization" to "Bearer "+cfg.getString(if(phaseF)"fAdminToken"else"adminToken"),"X-GrooveDL-Deployment" to partition.deployment,"X-GrooveDL-Generation" to partition.generation)
    fun barrier(path:String,action:String,before:Boolean=false):String=command("fault",JSONObject().put("path",path).put("action",action).put("before",before)).getString("id")
    fun waitBarrier(id:String){repeat(300){if(command("barrier",JSONObject().put("id",id)).getBoolean("reached"))return;Thread.sleep(20)};error("Fixture barrier timeout")}
    fun release(id:String){command("release",JSONObject().put("id",id))}
    fun pause(context:Context):Nothing{PrivateAtomicBlob(File(context.noBackupFilesDir,"marker")).locked{PrivateAtomicBlob(File(context.noBackupFilesDir,"marker")).replace("held".toByteArray())};while(true)Thread.sleep(1000)}
}
internal fun JsonValue.fields()=(this as JsonValue.Obj).fields
internal fun JsonValue.str()=(this as JsonValue.Str).value
internal fun JsonValue.number()=ExactJson.int64(this)
internal val eOwner=object:ReviewedSource {override fun <T> withLease(block:(()->Boolean)->T):T=block{true}}
internal fun obj(vararg values:Pair<String,JsonValue>)=ExactJson.obj(*values)
internal fun txt(v:String)=JsonValue.Str(v)
internal fun num(v:Long)=JsonValue.Num(v.toString())
internal fun eqJson(a:JsonValue?,b:JsonValue?)=check(a!=null&&b!=null&&StructuralJson.equal(a,b)){"Exact fixture data differs"}
internal inline fun fails(block:()->Unit):Throwable {try{block()}catch(e:Exception){return e};error("Expected safe rejection")}
