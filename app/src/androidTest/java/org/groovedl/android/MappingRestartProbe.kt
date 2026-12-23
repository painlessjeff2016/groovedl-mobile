package org.groovedl.android

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Recreates the REAL provider adapter with synthetic catalogue I/O, never contacts a provider. */
@RunWith(AndroidJUnit4::class)
class MappingRestartProbe {
    @Test fun freshAdapterCanReviewArchiveAndReplaceReadyOrUncertainPendingAfterProcessStop() {
        val mode=InstrumentationRegistry.getArguments().getString("mappingRestart")?:""
        assumeTrue(mode in setOf("seed-ready","verify-ready","seed-sending","verify-sending"))
        val base=InstrumentationRegistry.getInstrumentation().targetContext;val root=File(base.noBackupFilesDir,"phase-d-mapping-restart").apply{mkdirs()}
        val c=object:ContextWrapper(base) {
            override fun getNoBackupFilesDir()=File(root,"private").apply{mkdirs()}
            override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences("phase-d-mapping-restart-$name",mode)
        }
        val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","synthetic-restart","00000000-0000-4000-8000-000000000011")
        val source=MediaRef("youtube","track","AAAAAAAAAAA");val target=MediaRef("tido","track","Opaque:Restart")
        val caps=Capabilities.parse(ExactJson.parse(InstrumentationRegistry.getInstrumentation().context.assets.open("phase-d/capabilities-response.json").use{it.readBytes()}))
        val sessions=SessionStore(c)
        if(mode.startsWith("seed"))sessions.replace(Profile("synthetic-provider-token","https://example.test/addon","LOSSLESS",JSONObject()))
        val catalogue=IsolatedTidoCatalogue(sessions){listOf(Row("track",target.id,"Title","Artist"))}
        val imported=ImportedRecording(source,"Title",listOf("Artist"),true,provenance="synthetic music credits")
        fun pause():Nothing {File(root,"marker").writeText(mode.removePrefix("seed-"));while(true)Thread.sleep(1000)}
        var remote=false;var transmissions=0
        val a=object:ResourceAccess {
            override val partition=p
            override fun check(){}
            override fun commit(block:()->Unit)=block()
            override fun freeze(){throw AssertionError("Unexpected reset")}
            fun reply(v:JsonValue)=ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(p.deployment),"X-GrooveDL-Generation" to listOf(p.generation)),ExactJson.encode(v).toByteArray())
            fun page(rows:List<JsonValue> = emptyList(),after:Long=0)=ExactJson.obj("changes" to JsonValue.Arr(rows),"cursor" to JsonValue.Num(if(rows.isEmpty())after.toString()else"7"),"has_more" to JsonValue.Bool(false))
            override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?)=reply(page())
            override fun exchangeD(route:PhaseDRoute,after:Long?,body:ByteArray?):ServerResponse {
                if(route==PhaseDRoute.MAPPING_SET){transmissions++;File(root,"request").writeBytes(body!!);pause()}
                return reply(page(if(remote)listOf(MediaMapping(source,target,7).json())else emptyList(),after?:0))
            }
        }
        SQLiteResourceStorage(c).use{store->
            val engine=MappingEngine(a,store,caps);val w=MappingCandidateWorkflow(engine,catalogue)
            if(mode.startsWith("seed")) {
                ResourceEngine(a,store,caps).bootstrap(4);engine.pullPage();val review=w.begin(imported);w.use(review,w.search(review,"Title Artist").single(),true)
                File(root,"epoch").writeText(catalogue.epoch);File(root,"pending").writeText(ExactJson.encode(engine.pending(source)!!))
                if(mode=="seed-sending")engine.pushOne(source,catalogue.epoch,w.pendingOwner(catalogue.epoch))else pause()
            }else {
                val original=engine.pending(source)!!;assertNotEquals(File(root,"epoch").readText(),catalogue.epoch)
                assertEquals(if(mode=="verify-ready")"ready"else"sending",((original as JsonValue.Obj).fields.getValue("state") as JsonValue.Str).value)
                if(mode=="verify-sending")assertArrayEquals(File(root,"request").readBytes(),ExactJson.encode(original.fields.getValue("request")).toByteArray())else assertEquals(File(root,"pending").readText(),ExactJson.encode(original))
                val review=w.begin(imported)
                // A provider transition invalidates a review made before it, with no old-epoch bypass.
                sessions.replace(Profile("synthetic-other-provider","https://example.test/addon","LOSSLESS",JSONObject()))
                try{w.archivePending(review,true);fail("Stale account review")}catch(_:ProtocolFailure){}
                val fresh=w.begin(imported);w.archivePending(fresh,true);remote=true;engine.pullPage()
                val next=w.begin(imported);w.use(next,w.search(next,"Title Artist").single(),true)
                val pending=engine.pending(source) as JsonValue.Obj;assertEquals(catalogue.epoch,(pending.fields.getValue("provider_epoch") as JsonValue.Str).value)
                val request=(pending.fields.getValue("request") as JsonValue.Obj).fields;assertEquals(JsonValue.Num("7"),request.getValue("base_revision"));assertEquals(0,transmissions)
                val oldId=((original as JsonValue.Obj).fields.getValue("id") as JsonValue.Str).value
                assertNotEquals(oldId,(pending.fields.getValue("id") as JsonValue.Str).value)
                // The exact original frozen request/base/state survives native reopen via a read-only SQLite chunk query.
                android.database.sqlite.SQLiteDatabase.openDatabase(SQLiteResourceStorage.file(c).path,null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use{db->
                    val name="phase-d/mapping/archive/$oldId/abandoned";val raw=java.io.ByteArrayOutputStream()
                    db.rawQuery("SELECT payload FROM chunks WHERE name=? ORDER BY position",arrayOf(name)).use{v->while(v.moveToNext())raw.write(v.getBlob(0))}
                    assertEquals(ExactJson.encode(original),raw.toString("UTF-8"))
                }
                sessions.clear()
            }
        }
        if(mode.startsWith("verify")){root.deleteRecursively();base.deleteSharedPreferences("phase-d-mapping-restart-private_account")}
    }
}
