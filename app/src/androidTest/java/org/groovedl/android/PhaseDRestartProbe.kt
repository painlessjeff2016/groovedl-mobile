package org.groovedl.android

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Only an external disposable-emulator controller kills the seed after its durable marker. */
@RunWith(AndroidJUnit4::class)
class PhaseDRestartProbe {
    @Test fun reservationAndOutboxDraftBoundariesSurviveProcessStop() {
        val mode=InstrumentationRegistry.getArguments().getString("phaseD")?:""
        assumeTrue(mode in setOf("seed-reservation","verify-reservation","seed-outbox","verify-outbox"))
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(base.noBackupFilesDir,"phase-d-restart").apply{mkdirs()}
        val c=object:ContextWrapper(base) {
            override fun getNoBackupFilesDir()=File(root,"private").apply{mkdirs()}
            override fun getFilesDir()=File(root,"files").apply{mkdirs()}
            override fun getDataDir()=root
            override fun getSharedPreferences(name:String,mode:Int):SharedPreferences=base.getSharedPreferences("phase-d-restart-$name",mode)
        }
        val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","synthetic-restart","00000000-0000-4000-8000-000000000011")
        val caps=Capabilities.parse(ExactJson.parse(InstrumentationRegistry.getInstrumentation().context.assets.open("phase-d/capabilities-response.json").use{it.readBytes()}))
        val source=MediaRef("youtube","track","AAAAAAAAAAA");val target=MediaRef("tido","track","Opaque:Restart")
        val id="00000000-0000-4000-8000-000000000055";val row=Row("track",target.id,"Synthetic retained recording","Artist")
        val marker=File(root,"marker")
        fun stopAt(value:String):Nothing {marker.writeText(value);while(true)Thread.sleep(1000)}
        val access=object:ResourceAccess {
            override val partition=p
            override fun check(){}
            override fun commit(block:()->Unit)=block()
            override fun freeze(){throw AssertionError("Unexpected reset")}
            private fun reply(value:JsonValue)=ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(p.deployment),"X-GrooveDL-Generation" to listOf(p.generation)),ExactJson.encode(value).toByteArray())
            override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?)=reply(ExactJson.obj("changes" to JsonValue.Arr(emptyList()),"cursor" to JsonValue.Num("0"),"has_more" to JsonValue.Bool(false)))
            override fun exchangeD(route:PhaseDRoute,after:Long?,body:ByteArray?):ServerResponse {
                if(route==PhaseDRoute.HISTORY_APPEND) {
                    if(mode=="seed-outbox")stopAt("outbox-sending")
                    val sent=((ExactJson.parse(body!!) as JsonValue.Obj).fields.getValue("events") as JsonValue.Arr).items.single()
                    assertEquals(id,((sent as JsonValue.Obj).fields.getValue("event_id") as JsonValue.Str).value)
                    return reply(ExactJson.obj("results" to JsonValue.Arr(listOf(ExactJson.obj("event_id" to JsonValue.Str(id),"status" to JsonValue.Str("unchanged"),"revision" to JsonValue.Num("9"))))))
                }
                return reply(ExactJson.obj("changes" to JsonValue.Arr(emptyList()),"cursor" to JsonValue.Num((after?:0).toString()),"has_more" to JsonValue.Bool(false)))
            }
        }
        val db=LocalMusicDatabase(c);val scope=db.partition(p)
        if(mode=="seed-reservation"){marker.delete();db.recordHistory(scope,id,row,1000,30000,null)}
        val local=db.get(scope,"history",id)!!
        SQLiteResourceStorage(c).use{store->
            val history=HistoryEngine(access,store,caps,now={1000})
            if(mode=="seed-reservation")IsolatedHistorySource(db,scope){if(it=="history-reserved")stopAt("reservation-committed")}.prepare(history,id,local.revision,target,true)
            else if(mode=="verify-reservation") {
                assertNull(history.pending(id));IsolatedHistorySource(db,scope).prepare(history,id,local.revision,target,true)
                assertEquals(id,history.events().single().id);assertEquals(1,db.outbox(scope).size);marker.delete()
            }else if(mode=="seed-outbox") {
                marker.delete();ResourceEngine(access,store,caps).bootstrap(4);history.pullPage()
                val mapping=MappingEngine(access,store,caps);mapping.pullPage()
                mapping.prepare(MappingIntent(source,target,0),"provider",object:ReviewedSource{override fun <T> withLease(block:(()->Boolean)->T):T=block{true}},true)
                val drafts=SQLitePortableDrafts(c,access) // Keep the committed WAL open until the external stop.
                val draft=drafts.create(ExactJson.obj("safe" to JsonValue.Str("retained draft")));File(root,"draft-id").writeText(draft.id)
                history.pushOne();drafts.close()
            }else {
                assertEquals("sending",((history.pending(id) as JsonValue.Obj).fields.getValue("state") as JsonValue.Str).value)
                assertEquals(id,history.events().single().id);assertEquals(1,db.outbox(scope).size)
                assertNotNull(MappingEngine(access,store,caps).pending(source))
                SQLitePortableDrafts(c,access).use{drafts->drafts.withDraft(File(root,"draft-id").readText()){assertEquals("retained draft",((it.value as JsonValue.Obj).fields.getValue("safe") as JsonValue.Str).value)}}
                history.recover(id,true);history.pushOne();assertEquals("acked",((history.pending(id) as JsonValue.Obj).fields.getValue("state") as JsonValue.Str).value)
            }
        }
        db.close()
        if(mode=="verify-outbox"){LocalMusicDatabase.closeOpenHandles(c);root.deleteRecursively();for(name in listOf("library","saved_playlist_index","private_account"))base.deleteSharedPreferences("phase-d-restart-$name")}
    }
}
