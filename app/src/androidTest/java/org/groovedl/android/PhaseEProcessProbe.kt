package org.groovedl.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Held seeds never return/pass; host force-stops ONLY the fresh disposable fixture process. */
@RunWith(AndroidJUnit4::class)
class PhaseEProcessProbe {
    @Test fun durableBoundariesCompareActualRuntimeAndNativeReopenedState() {
        val args=InstrumentationRegistry.getArguments();val mode=args.getString("phaseE")?:"";val boundary=args.getString("boundary")?:""
        assumeTrue(mode in setOf("seed","verify"));check(boundary in setOf("before-local-commit","local-commit","wire-claim","remote-commit","ack-before-pull","pending-state","history-reservation"))
        val f=PhaseEFixture();val name=boundary;val c=f.context(name)
        val client=if(mode=="seed")f.client(name)else f.resume(name)
        client.use{a->
            var armed=false
            val db=LocalMusicDatabase(c){if(armed&&boundary=="before-local-commit"&&it=="before-commit")f.pause(c)};val scope=db.partition(a.partition);val state=File(c.noBackupFilesDir,"state.json")
            if(mode=="seed") {
                a.bootstrap();val id=uuid();val row=Row("track","actual:recording","Synthetic played recording");val time=System.currentTimeMillis()
                state.writeText(JSONObject().put("event",id).put("time",time).put("account",a.partition.account).put("installation",db.installationId()).toString())
                armed=true;db.recordHistory(scope,id,row,time,30000,null);armed=false
                if(boundary=="local-commit")f.pause(c)
                if(boundary=="history-reservation")IsolatedHistorySource(db,scope){f.pause(c)}.prepare(a.history,id,1,MediaRef("tido","track",row.id),true)
                else IsolatedHistorySource(db,scope).prepare(a.history,id,1,MediaRef("tido","track",row.id),true)
                a.engine.prepare(Resource.FAVOURITES,ApprovedResourceIntent(uuid(),1,"restart-track","track",false,obj("title" to txt("Restart invariant"))),eOwner)
                state.writeText(JSONObject(state.readText()).put("mutation",ExactJson.encode(a.engine.retained(Resource.FAVOURITES).single().fields().getValue("mutation"))).toString())
                if(boundary=="wire-claim") {
                    // The server receives nothing: hook pauses after durable claim, before real transport.
                    val intercepted=object:ResourceAccess by a.access {
                        override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?):ServerResponse {
                            if(method=="POST")f.pause(c)
                            return a.access.exchange(resource,path,method,body)
                        }
                    }
                    ResourceEngine(intercepted,a.resources,a.caps).pushOne(Resource.FAVOURITES)
                }
                if(boundary=="remote-commit") {
                    val barrier=f.barrier("/api/v1/favourites/sync","hold")
                    Thread{f.waitBarrier(barrier);state.writeText(JSONObject(state.readText()).put("barrier",barrier).toString());f.pause(c)}.apply{isDaemon=true;start()}
                    a.engine.pushOne(Resource.FAVOURITES)
                    error("Expected host process stop before acknowledgement")
                }
                a.engine.pushOne(Resource.FAVOURITES)
                if(boundary=="ack-before-pull")f.pause(c)
                a.bootstrap()
                if(boundary=="pending-state") {
                    a.engine.prepare(Resource.FAVOURITES,ApprovedResourceIntent(uuid(),1,"restart-track","track",false,obj("title" to txt("Pending local edit"))),eOwner)
                    f.client(name+"-contender",a.user,false).use{contender->contender.bootstrap();contender.engine.prepare(Resource.FAVOURITES,ApprovedResourceIntent(uuid(),1,"restart-track","track",false,obj("title" to txt("Remote conflicting edit"))),eOwner);contender.engine.pushOne(Resource.FAVOURITES)}
                    a.engine.pushOne(Resource.FAVOURITES);a.bootstrap()
                    a.mappings.prepare(MappingIntent(MediaRef("youtube","track","AAAAAAAAAAA"),MediaRef("tido","track","target"),0),"synthetic-provider",eOwner,true)
                    val deleted=uuid();a.history.delete(deleted,true)
                    val draft=SQLitePortableDrafts(c,a.access).use{it.create(obj("notes" to txt("Retained explicit draft")))}
                    state.writeText(JSONObject(state.readText()).put("deleted",deleted).put("draft",draft.id).put("mapping",ExactJson.encode(a.mappings.pending(MediaRef("youtube","track","AAAAAAAAAAA"))!!)).toString())
                    f.pause(c)
                }
                error("Unreachable seed stage")
            }else {
                val saved=JSONObject(state.readText());val id=saved.getString("event")
                assertEquals(saved.getString("installation"),db.installationId());assertEquals(if(boundary=="before-local-commit")0 else 1,db.outbox(scope).size)
                if(saved.has("barrier"))f.release(saved.getString("barrier"))
                if(boundary=="before-local-commit") {
                    assertNull(db.get(scope,"history",id));db.recordHistory(scope,id,Row("track","actual:recording","Synthetic played recording"),saved.getLong("time"),30000,null)
                }
                if(boundary in setOf("before-local-commit","local-commit","history-reservation")) {
                    assertNull(a.history.pending(id));IsolatedHistorySource(db,scope).prepare(a.history,id,1,MediaRef("tido","track","actual:recording"),true)
                    assertEquals(0L,a.engine.cursor(Resource.FAVOURITES))
                }else {
                    val pending=a.engine.retained(Resource.FAVOURITES).single{it.fields().getValue("mutation").fields().getValue("metadata").fields().getValue("title").str()=="Restart invariant"};eqJson(ExactJson.parse(saved.getString("mutation")),pending.fields().getValue("mutation"));assertEquals(if(boundary in setOf("wire-claim","remote-commit"))"sending"else"acked",pending.fields().getValue("state").str())
                    if(boundary in setOf("wire-claim","remote-commit")){a.engine.recoverInterrupted(Resource.FAVOURITES,true);assertEquals(PushProgress.ACKNOWLEDGED,a.engine.pushOne(Resource.FAVOURITES))}
                    a.bootstrap();assertNotNull(a.engine.view(Resource.FAVOURITES,"restart-track").remote)
                }
                // Compare true remote events via a second independent persisted manager/client.
                a.bootstrap();a.history.pushOne();a.history.pullPage()
                f.client(name+"-observer",a.user,false).use{observer->observer.bootstrap();assertEquals(1,observer.history.events().count{it.id==id});eqJson(a.history.events().single{it.id==id}.json(),observer.history.events().single{it.id==id}.json())}
                if(boundary=="pending-state") {
                    eqJson(ExactJson.parse(saved.getString("mapping")),a.mappings.pending(MediaRef("youtube","track","AAAAAAAAAAA")))
                    assertEquals("ready",a.history.pending(saved.getString("deleted"))!!.fields().getValue("state").str())
                    assertTrue(a.engine.retained(Resource.FAVOURITES).any{it.fields().getValue("state").str()=="conflict"})
                    SQLitePortableDrafts(c,a.access).use{it.withLease{read->assertTrue(ExactJson.encode(read()).contains("Retained explicit draft"))}}
                }
            };db.close()
        }
    }
}
