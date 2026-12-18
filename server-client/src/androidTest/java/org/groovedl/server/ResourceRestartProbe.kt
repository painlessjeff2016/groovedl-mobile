package org.groovedl.server

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Seed pauses after durable send claim; external runner stops ONLY this disposable test package. */
@RunWith(AndroidJUnit4::class)
class ResourceRestartProbe {
    @Test fun resourceCursorLargeBaselineAndFrozenSendingIntentSurviveProcessDeath() {
        val mode=InstrumentationRegistry.getArguments().getString("phaseC")
        assumeTrue(mode in setOf("seed","verify"))
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(base.noBackupFilesDir,"phase-c-restart-fixture")
        if(mode=="seed")root.deleteRecursively()
        val c=object:ContextWrapper(base){override fun getNoBackupFilesDir()=root.apply{mkdirs()}}
        val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","synthetic-account","00000000-0000-4000-8000-000000000011")
        val caps=Capabilities("0.4.5-draft","0.8.9-alpha.6",false,Resource.entries.associate{it.path to it.budget},20971520,
            listOf("revision_journals","tombstones","quarantine_projection","taste_preferences_v1","structured_errors").associateWith{true},listOf(1,2,3,4,5,6))
        val tracks=(0 until 10000).map{ExactJson.obj("id" to ExactJson.text("occurrence:$it"),"title" to ExactJson.text("Repeated track"),"track" to ExactJson.text("tido:1"))}
        val metadata=ExactJson.obj("name" to ExactJson.text("Large synthetic playlist"),"tracks" to JsonValue.Arr(tracks),"opaque" to ExactJson.text("é".repeat(300000)),"literal" to ExactJson.obj("\u0024serde_json::private::Number" to ExactJson.text("9007199254740993")))
        val remote=RemoteRecord("playlist:1","playlist",5,false,metadata)
        val op="00000000-0000-4000-8000-000000000088"
        val access=object:ResourceAccess {
            override val partition=p
            override fun check(){}
            override fun commit(block:()->Unit)=block()
            override fun freeze(){throw AssertionError("Unexpected identity reset")}
            override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?):ServerResponse {
                val value=if(method=="POST") {
                    if(mode=="seed") {
                        InstrumentationRegistry.getInstrumentation().sendStatus(0,android.os.Bundle().apply{putString("phaseC","sent")})
                        Thread.sleep(45000);fail("Expected external process stop after durable send claim")
                    }
                    val sent=array(ExactJson.parse(body!!).objectFields().required("changes")).single().objectFields()
                    assertEquals(5L,sent.long("base_revision"));assertTrue(StructuralJson.equal(metadata,sent.required("metadata")))
                    ExactJson.obj("results" to JsonValue.Arr(listOf(ExactJson.obj("key" to ExactJson.text("playlist:1"),"status" to ExactJson.text("unchanged"),"revision" to jlong(5)))))
                }else {
                    val after=path.substringAfter("after=").toLong()
                    val rows=if(resource==Resource.LIBRARY&&after<5)listOf(remote.json())else emptyList()
                    ExactJson.obj("changes" to JsonValue.Arr(rows),"cursor" to jlong(if(rows.isEmpty())after else 5),"has_more" to jbool(false))
                }
                return ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(p.deployment),"X-GrooveDL-Generation" to listOf(p.generation)),bytes(value))
            }
        }
        SQLiteResourceStorage(c).use{store->
            val engine=ResourceEngine(access,store,caps)
            if(mode=="seed") {
                assertTrue(engine.bootstrap(4));engine.prepare(Resource.LIBRARY,ApprovedResourceIntent(op,1,"playlist:1","playlist",false,metadata)){true}
                engine.pushOne(Resource.LIBRARY)
            }else {
                assertEquals(5L,engine.cursor(Resource.LIBRARY));assertTrue(StructuralJson.equal(metadata,engine.view(Resource.LIBRARY,"playlist:1").remote!!.metadata))
                val frozen=engine.retained(Resource.LIBRARY).single().objectFields();assertEquals("sending",frozen.string("state"));assertEquals(op,frozen.required("intent").objectFields().string("operation"));assertEquals(5L,frozen.required("mutation").objectFields().long("base_revision"))
                engine.recoverInterrupted(Resource.LIBRARY,true);assertEquals(PushProgress.ACKNOWLEDGED,engine.pushOne(Resource.LIBRARY));assertEquals(5L,engine.cursor(Resource.LIBRARY));assertTrue(engine.bootstrap(4))
                assertEquals("acked",engine.retained(Resource.LIBRARY).single().objectFields().string("state"));assertEquals(10000,array(engine.view(Resource.LIBRARY,"playlist:1").remote!!.metadata.objectFields().required("tracks")).size)
            }
        }
        if(mode=="verify")root.deleteRecursively()
    }
}
