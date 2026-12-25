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

@RunWith(AndroidJUnit4::class)
class PhaseFRestartProbe {
    @Test fun actualProductCommitBeforeAckSurvivesForceStop(){
        val mode=InstrumentationRegistry.getArguments().getString("phaseF");assumeTrue(mode in setOf("seed","verify"))
        val f=PhaseEFixture(phaseF=true);val name="f-process";val a=if(mode=="seed")f.client(name)else f.resume(name)
        a.use{
            val db=LocalMusicDatabase(a.context);val c=ManualFavourites(db,a.manager,a.resources){a.access};val file=File(a.context.noBackupFilesDir,"state.json")
            if(mode=="seed"){
                c.optIn(true);db.saveLibrary(LocalMusicDatabase.UNOWNED,"favorites",listOf(FavouriteProjection.catalogue(Row("track","process","Synthetic product process"))))
                c.adopt(c.reviewOwnership(),true)
                c.dispatch(c.preview(true),true);c.project(c.preview(true),true)
                val parent=db.outbox(c.scope()).single().id
                f.client("f-process-remote",a.user,false).use{b->
                    val other=ManualFavourites(LocalMusicDatabase(b.context),b.manager,b.resources){b.access};other.optIn(true);other.project(other.preview(true),true)
                    other.database.saveLibrary(other.scope(),"favorites",other.owned().map{it.copy(title="Process remote edit")});other.dispatch(other.preview(true),true);other.project(other.preview(true),true);other.database.close()
                }
                db.saveLibrary(c.scope(),"favorites",c.owned().map{it.copy(title="Process reviewed reconciliation")})
                c.reconcile(c.preview(true),"tido:track:process",true,true)
                val child=db.outbox(c.scope()).single{it.record.collection=="reconciliation"}
                val v=c.preview(true);val barrier=f.barrier("/api/v1/favourites/sync","hold")
                file.writeText(JSONObject().put("account",a.partition.account).put("scope",c.scope()).put("barrier",barrier).put("source",child.id).put("parent",parent).put("child",child.record.payload).put("occurrence",db.entries(c.scope(),"library","favorites").single().id).toString())
                Thread{
                    f.waitBarrier(barrier)
                    val wire=a.engine.retained(Resource.FAVOURITES).single{it.fields().getValue("intent").fields()["source_operation"]==jsonText(child.id)} as JsonValue.Obj
                    file.writeText(JSONObject(file.readText()).put("mutation",ExactJson.encode(wire.fields.getValue("mutation"))).toString())
                    f.pause(a.context)
                }.apply{isDaemon=true;start()}
                c.resume(v,true);error("Expected host force-stop before product ack")
            }else{
                val saved=JSONObject(file.readText());assertEquals(saved.getString("scope"),c.scope());assertTrue(c.optedIn());assertEquals(saved.getString("source"),db.operation(c.scope(),saved.getString("source"))!!.id);assertEquals(saved.getString("occurrence"),db.entries(c.scope(),"library","favorites").single().id)
                f.release(saved.getString("barrier"));val v=c.preview(true);val wire=v.wires.single{it.fields().getValue("intent").fields()["source_operation"]==jsonText(saved.getString("source"))} as JsonValue.Obj
                assertEquals(jsonText("sending"),wire.fields["state"]);eqJson(ExactJson.parse(saved.getString("mutation")),wire.fields.getValue("mutation"))
                c.recover(v,true);c.resume(c.preview(true),true);c.project(c.preview(true),true)
                assertEquals(saved.getString("child"),db.operation(c.scope(),saved.getString("source"))!!.record.payload)
                assertNotNull(db.operation(c.scope(),saved.getString("parent")))
                val childParent=jsonObject(saved.getString("child")).text("parent");assertNotNull(db.operation(c.scope(),childParent));assertNotEquals(saved.getString("source"),childParent)
                a.resources.transaction(a.partition,Resource.FAVOURITES,{it()}){t->assertEquals(saved.getString("source"),t.get("source/${saved.getString("source")}/tido:track:process"))}
                assertEquals("Process reviewed reconciliation",c.owned().single().title)
                assertEquals(1,c.owned().size);assertEquals(1L,ResourceAdapter(Resource.FAVOURITES,a.access,a.caps).list(0).count)
                assertEquals(saved.getString("source"),db.operation(c.scope(),saved.getString("source"))!!.id);assertEquals(saved.getString("occurrence"),db.entries(c.scope(),"library","favorites").single().id)
            };db.close()
        }
    }
}
