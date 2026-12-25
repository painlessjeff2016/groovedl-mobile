package org.groovedl.android

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** No test CA/controller, arbitrary origin, provider call, TLS bypass or production composition. */
@RunWith(AndroidJUnit4::class)
class PhaseGPhysicalPilotTest {
    @Test fun explicitlyApprovedSyntheticUiSession(){
        val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext
        require(context.packageName=="org.groovedl.android.physicalpilot")
        require(InstrumentationRegistry.getArguments().getString("phaseGGo")=="confirmed")
        val cfg=JSONObject(File(context.noBackupFilesDir,"phase-g/config.json").readText())
        require(cfg.getInt("user")==android.os.Process.myUid()/100000)
        require(cfg.getString("username").matches(Regex("G_[a-zA-Z0-9_]{8,60}")))
        val origin=ServerOrigin.parse(cfg.getString("origin"));require(origin.value==cfg.getString("origin"))
        val host=java.net.URI(origin.value).host
        val foreground=AtomicBoolean(false);val requests=AtomicInteger();val mutations=AtomicInteger()
        val seconds=cfg.getInt("max_seconds");require(seconds in 30..600);val deadline=android.os.SystemClock.elapsedRealtime()+seconds*1000L
        val allowedKeys=(0 until cfg.getJSONArray("allowed_favourite_keys").length()).map{cfg.getJSONArray("allowed_favourite_keys").getString(it)}.toSet()
        require(allowedKeys==setOf("tido:track:G_SYNTHETIC_0","tido:track:G_SYNTHETIC_1"))
        val allowedAccounts=(0 until cfg.getJSONArray("allowed_accounts").length()).map{cfg.getJSONArray("allowed_accounts").getString(it)}.toSet()
        require(cfg.getString("account") in allowedAccounts&&allowedAccounts.size in 1..2)
        fun active(){require(foreground.get()&&android.os.SystemClock.elapsedRealtime()<deadline){"Foreground window ended"}}
        val client=OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(15,java.util.concurrent.TimeUnit.SECONDS).readTimeout(25,java.util.concurrent.TimeUnit.SECONDS)
            .dns(object:okhttp3.Dns { override fun lookup(hostname:String):List<InetAddress> { require(hostname==host);return InetAddress.getAllByName(hostname).toList().also{ips->require(ips.isNotEmpty()&&ips.all{PhaseGPrivatePolicy.privateAddress(it)})} } }).build()
        // Same accepted one-exchange transport, default Android TLS roots and hostname verifier.
        val constructor=HttpsServerTransport::class.java.getDeclaredConstructor(OkHttpClient::class.java).apply{isAccessible=true}
        val normal=constructor.newInstance(client) as HttpsServerTransport
        val transport=ServerTransport{r->
            active();require(requests.incrementAndGet()<=100);require(r.origin==origin)
            val read=r.method=="GET"&&(r.path in setOf("/api/v1/capabilities","/api/v1/dataset","/api/v1/me")||Regex("/api/v1/(favourites|profiles|library|songs)/changes\\?after=(0|[1-9][0-9]*)").matches(r.path))
            val write=r.method=="POST"&&r.path in setOf("/api/v1/login","/api/v1/favourites/sync")
            require(read||write){"Route outside synthetic manual favourites scope"};normal.execute(r)
        }
        val manager=ServerSessionManager(AndroidServerStorage(context).vault,transport)
        val db=LocalMusicDatabase(context);val original=db.syncSnapshot(LocalMusicDatabase.UNOWNED,"favorites")?:error("Run the reviewed offline synthetic seed first")
        require(original.second.size==501&&original.second.all{Row.storageSaved(it.payload).id.startsWith("G_SYNTHETIC_")})
        SQLiteResourceStorage(context).use{storage->
            val sync=ManualFavourites(db,manager,storage,maxBatches=1){
                active()
                val delegate=ServerSessionManager::class.java.declaredMethods.single{it.name.startsWith("isolatedResourceAccess")}.apply{isAccessible=true}.invoke(manager) as ResourceAccess
                require(delegate.partition.account in allowedAccounts&&delegate.partition.origin==origin&&delegate.partition.deployment==cfg.getString("deployment")&&delegate.partition.generation==cfg.getString("generation"))
                object:ResourceAccess by delegate {
                    override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?):ServerResponse {
                        active()
                        if(method=="POST"){
                            require(resource==Resource.FAVOURITES&&path=="/api/v1/favourites/sync"&&body!=null)
                            val changes=((ExactJson.parse(body) as JsonValue.Obj).fields.getValue("changes") as JsonValue.Arr).items
                            require(changes.size in 1..2&&changes.all{((it as JsonValue.Obj).fields.getValue("key") as JsonValue.Str).value in allowedKeys})
                            require(mutations.addAndGet(changes.size)<=20){"Reviewed mutation budget reached; data retained"}
                        }
                        return delegate.exchange(resource,path,method,body)
                    }
                }
            }
            val app=context.applicationContext as GrooveApplication
            val activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
            lateinit var ui:ServerSyncUi
            val lifecycle=androidx.lifecycle.LifecycleEventObserver{_,event->
                if(event==androidx.lifecycle.Lifecycle.Event.ON_START)foreground.set(true)
                if(event==androidx.lifecycle.Lifecycle.Event.ON_STOP||event==androidx.lifecycle.Lifecycle.Event.ON_DESTROY){foreground.set(false);sync.stop();if(event==androidx.lifecycle.Lifecycle.Event.ON_STOP)ui.pause()}
            }
            fun root()=inst.uiAutomation.rootInActiveWindow?.takeIf{it.packageName?.toString()==context.packageName}
            fun waitFor(test:()->Boolean){val end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(35);while(!test()&&System.nanoTime()<end)Thread.sleep(40);assertTrue(test())}
            fun node(text:String)=root()?.findAccessibilityNodeInfosByText(text)?.firstOrNull{it.text?.toString()?.equals(text,true)==true}
            fun click(text:String){waitFor{node(text)!=null};var n=node(text)!!;while(!n.isClickable)n=n.parent;assertTrue(n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));Thread.sleep(80)}
            fun nodes(n:android.view.accessibility.AccessibilityNodeInfo):List<android.view.accessibility.AccessibilityNodeInfo> = listOf(n)+(0 until n.childCount).flatMap{n.getChild(it)?.let{child->nodes(child)}.orEmpty()}
            fun fill(hint:String,value:String){
                fun field()=root()?.let{nodes(it)}?.firstOrNull{it.hintText?.toString()==hint}
                waitFor{field()!=null}
                assertTrue(field()!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT,android.os.Bundle().apply{putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value)}))
            }
            try{
                inst.runOnMainSync{ui=ServerSyncUi(activity,sync,app.executor);activity.lifecycle.addObserver(lifecycle);ui.show()}
        val discovered=manager.discover(origin)
        require(discovered.dataset.deployment==cfg.getString("deployment")&&discovered.dataset.generation==cfg.getString("generation"))
        require(discovered.capabilities.serverVersion=="0.8.9-alpha.6"&&!discovered.capabilities.mobileReady)

                if(InstrumentationRegistry.getArguments().getString("phaseGMode")=="interactive"){
                    // Operator-authored matrix remains NOT RUN until separately observed/recorded.
                    while(android.os.SystemClock.elapsedRealtime()<deadline&&!activity.isFinishing)Thread.sleep(200)
                    sync.disconnect();return@use
                }
                click("Connect to GrooveDL Server");fill("HTTPS server origin",origin.value);fill("Server username",cfg.getString("username"));fill("Independent server password",cfg.getString("password"))
                click("Discover and review identity");click("Confirm");waitFor{manager.state.identity!=null&&node("Manual favourites: Off")!=null}
                require(manager.state.identity!!.partition.account==cfg.getString("account"));assertFalse(sync.optedIn())
                click("Manual favourites: Off");click("Confirm");waitFor{sync.optedIn()&&node("Manual favourites: On")!=null}
                click("Refresh inventory and preview");waitFor{sync.status.startsWith("Fresh review")&&!sync.running}
                val empty=sync.preview(false);require(empty.remote.isEmpty()&&empty.wires.isEmpty()&&empty.source==null)
                for(index in 0..1){click("Review local ownership");click("Copy selected verified favourites");click("Copy G synthetic $index");click("Confirm");waitFor{sync.owned().size==index+1&&node("Refresh inventory and preview")!=null}}
                click("Refresh inventory and preview");waitFor{node("Confirm manual upload")!=null};click("Confirm manual upload");click("Confirm");waitFor{sync.status.startsWith("Dispatch finished")&&!sync.running}
                click("Refresh inventory and preview");waitFor{node("Confirm account projection")!=null};click("Confirm account projection");click("Confirm");waitFor{sync.status.startsWith("Confirmed favourites")&&!sync.running}
                assertEquals(2,sync.owned().size);assertEquals(original,db.syncSnapshot(LocalMusicDatabase.UNOWNED,"favorites"))
                inst.runOnMainSync{ui.show()}
                click("Disconnect and retain data");waitFor{manager.state.identity==null};assertNull(manager.state.identity)
            }finally{foreground.set(false);inst.runOnMainSync{activity.lifecycle.removeObserver(lifecycle);ui.close();activity.finish()}}
        }
        db.close()
    }
}
