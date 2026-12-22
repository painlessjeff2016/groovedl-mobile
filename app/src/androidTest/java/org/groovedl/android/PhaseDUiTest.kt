package org.groovedl.android

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhaseDUiTest {
    private fun views(v:View):List<View> = listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap{views(v.getChildAt(it))}else emptyList()
    @Test fun mappingPanelShowsProvenanceAndRequiresSeparateExplicitUseAction() {
        val inst=InstrumentationRegistry.getInstrumentation();val c=MusicFixtureContext(inst.targetContext);val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","ui-synthetic","00000000-0000-4000-8000-000000000011")
        val cap=Capabilities.parse(ExactJson.parse(inst.context.assets.open("phase-d/capabilities-response.json").use{it.readBytes()}))
        val app=inst.targetContext.applicationContext as GrooveApplication;val automatic=app.updates.automatic;app.updates.automatic=false
        val activity=inst.startActivitySync(Intent(inst.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        val source=MediaRef("youtube","track","AAAAAAAAAAA");val target=MediaRef("tido","track","Opaque:Candidate")
        val access=object:ResourceAccess {
            override val partition=p
            override fun check(){}
            override fun commit(block:()->Unit)=block()
            override fun freeze(){}
            private fun response()=ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(p.deployment),"X-GrooveDL-Generation" to listOf(p.generation)),"{\"changes\":[],\"cursor\":0,\"has_more\":false}".toByteArray())
            override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?)=response()
            override fun exchangeD(route:PhaseDRoute,after:Long?,body:ByteArray?)=response()
        }
        try {
            SQLiteResourceStorage(c).use{store->
                ResourceEngine(access,store,cap).bootstrap(4);val engine=MappingEngine(access,store,cap);engine.pullPage()
                val catalogue=object:MappingCatalogue {override val epoch="synthetic";override fun search(query:String)=listOf(Recording(target,"Title",listOf("Artist")));override fun <T> withLease(block:()->T):T=block()}
                val workflow=MappingCandidateWorkflow(engine,catalogue);val review=workflow.begin(ImportedRecording(source,"Original title",listOf("Uploader"),false,provenance="Uploader channel only"))
                lateinit var panel:MappingReviewPanel
                inst.runOnMainSync {panel=MappingReviewPanel(activity,workflow,review,java.util.concurrent.Executor{it.run()});activity.setContentView(panel);panel.query.setText("Title Artist");panel.search.performClick()}
                inst.waitForIdleSync()
                assertNull(engine.pending(source))
                inst.runOnMainSync {
                    assertTrue(views(panel).filterIsInstance<TextView>().any{it.text.contains("youtube/track/AAAAAAAAAAA")})
                    assertTrue(views(panel).filterIsInstance<TextView>().any{it.text.contains("tido/track/Opaque:Candidate")})
                    val candidate=views(panel).filterIsInstance<TextView>().first{it.text.startsWith("Candidate")};candidate.performClick()
                }
                assertNull(engine.pending(source))
                inst.runOnMainSync{views(panel).filterIsInstance<Button>().single{it.text=="Use this recording"}.performClick()};inst.waitForIdleSync()
                assertNotNull(engine.pending(source));assertNull(engine.current(source));assertTrue(ResourceEngine(access,store,cap).retained(Resource.FAVOURITES).isEmpty())
            }
        }finally{inst.runOnMainSync{activity.finish()};app.updates.automatic=automatic;c.dispose()}
    }
    @Test fun isolatedFutureProfileAndHistoryInvalidationNeverMutatesOriginalMixOrQueue() {
        val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","future-synthetic","00000000-0000-4000-8000-000000000011")
        val track=MediaRef("tido","track","id");val artist=MediaRef("tido","artist","artist:A");val row=Row("track","id","Title","Display")
        val event=ListeningEvent.measured("00000000-0000-4000-8000-000000000055",p.generation,track,1000,30000,null)
        val catalogue=mapOf(track to Recording(track,"Title",listOf("Display"),artistRefs=listOf(artist)))
        val mix=DailyMix("original","Mix",listOf("Display"),listOf(row));val original=listOf(mix);var calls=0
        val cache=IsolatedFutureMixes(p);val refs=mapOf(row.key to track)
        fun generate(events:List<ListeningEvent>,selection:RemoteRecord?=null,profile:RemoteRecord?=null)=cache.get(selection,profile,events,catalogue,refs,"local-1"){calls++;original}
        assertEquals(original,generate(listOf(event)));assertEquals(original,generate(listOf(event)));assertEquals(1,calls)
        generate(emptyList());assertEquals(2,calls)
        val rule=ExactJson.obj("artist" to artist.json(),"display_name" to JsonValue.Str("Display"),"action" to JsonValue.Str("exclude"))
        val profile=RemoteRecord("p","profile",1,false,TasteAuthoring.profile("Profile",listOf(rule),emptyList()))
        val selection=RemoteRecord("active","selection",1,false,TasteEvaluation.selection(null,"p"))
        assertTrue(generate(emptyList(),selection,profile).single().tracks.isEmpty());assertEquals(listOf(row),mix.tracks);assertEquals(listOf(row),original.single().tracks)
        assertEquals(original,generate(emptyList(),RemoteRecord("active","selection",2,false,TasteEvaluation.selection(selection.metadata,null)),profile))
        val beforeHydrationChange=calls
        val changed=mapOf(track to Recording(track,"Title",listOf("Updated display credit"),artistRefs=listOf(artist)))
        cache.get(null,null,emptyList(),changed,refs,"local-1"){calls++;original}
        assertEquals(beforeHydrationChange+1,calls);assertEquals(listOf(row),mix.tracks)
    }
}
