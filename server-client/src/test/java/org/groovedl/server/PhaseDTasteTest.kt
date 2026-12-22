package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test

class PhaseDTasteTest {
    @Test fun multiArtistExclusionWinsAndNamesNeverSubstituteForIdentities() {
        fun rule(id:String,action:String)=ExactJson.obj("artist" to MediaRef("tido","artist",id).json(),"display_name" to ExactJson.text("Name"),"action" to ExactJson.text(action)).let{if(action=="include")JsonValue.Obj(it.fields+("weight" to jlong(5)))else it}
        val profile=TasteAuthoring.profile("Named",listOf(rule("Artist:A","include"),rule("Artist:B","exclude")),emptyList())
        val excluded=TasteEvaluation.evaluate(profile,listOf(MediaRef("tido","artist","Artist:A"),MediaRef("tido","artist","Artist:B")),emptyList());assertTrue(excluded.excluded)
        assertEquals(0,TasteEvaluation.evaluate(profile,listOf(MediaRef("tido","artist","artist:a")),emptyList()).ordinal)
        assertEquals(5,TasteEvaluation.evaluate(profile,listOf(MediaRef("tido","artist","Artist:A")),emptyList()).ordinal)
        val future=JsonValue.Obj(profile.objectFields()+("schema_version" to jlong(2)));assertFalse(TasteEvaluation.evaluate(future,emptyList(),emptyList()).supported)
        assertFalse(TasteEvaluation.selected(null,null,emptyList(),emptyList()).supported)
    }
    @Test fun utf8LimitsGenreWhitespaceDuplicatesAndUnknownExtensionsAreAuthoringBoundaries() {
        fun genre(s:String)=ExactJson.obj("genre" to ExactJson.text(s),"action" to ExactJson.text("include"),"weight" to jlong(1))
        rejected<ProtocolFailure>{TasteAuthoring.profile("x",emptyList(),listOf(genre(" ROCK "),genre("rock")))}
        rejected<ProtocolFailure>{TasteAuthoring.profile("é".repeat(129),emptyList(),emptyList())}
        rejected<ProtocolFailure>{TasteAuthoring.profile("\u0085",emptyList(),emptyList())}
        TasteAuthoring.profile("\uFEFF",emptyList(),emptyList())
        rejected<ProtocolFailure>{TasteAuthoring.preferences(quality="MAX")}
        val base=RemoteRecord("settings","preferences",7,false,ExactJson.obj("schema_version" to jlong(1),"future" to ExactJson.obj("opaque" to JsonValue.Num("9007199254740993")),"quality_intent" to ExactJson.text("future-quality")))
        val draft=TasteDraft.edit(base,mapOf("provider_preference" to FieldEdit.Set(ExactJson.text("tido"))))
        assertEquals(base.metadata.objectFields()["quality_intent"],draft.local.objectFields()["quality_intent"])
        rejected<ProtocolFailure>{TasteDraft.edit(base,mapOf("future" to FieldEdit.Remove))}
    }
    @Test fun observedBaseIsNotSilentlyRebasedByLocalPreparation() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4)
        val old=RemoteRecord("settings","preferences",7,false,TasteAuthoring.preferences(quality="standard"))
        val latest=RemoteRecord("settings","preferences",8,false,TasteAuthoring.preferences(quality="hires_preferred"))
        s.transaction(partitionA,Resource.LIBRARY,{it()}){it.put("remote/settings",ExactJson.encode(latest.json()))}
        val intent=ApprovedResourceIntent(java.util.UUID.randomUUID().toString(),1,"settings","preferences",false,TasteAuthoring.preferences(quality="lossless_preferred"))
        rejected<ProtocolFailure>{e.prepare(Resource.LIBRARY,intent,testSource{true},old.json())}
        assertTrue(e.retained(Resource.LIBRARY).isEmpty());assertEquals(8L,e.view(Resource.LIBRARY,"settings").remote!!.revision)
    }
    @Test fun staticRetriesRespectFloorsAndDoNotRetryPermanentClasses() {
        assertEquals(1301L,retryDue(ResourceHttpFailure(429),1,1000,1));assertEquals(Long.MAX_VALUE,retryDue(ResourceHttpFailure(429,Long.MAX_VALUE),1,1000,1))
        assertEquals(1003L,retryDue(TransportFailure(),1,1000,1));assertNull(retryDue(ProtocolFailure(),1,1000,1));assertNull(retryDue(ResourceHttpFailure(507),1,1000,1))
        val local=TasteAuthoring.preferences(quality="hires_preferred");val plan=PortableQuality.plan(local,"MAX",setOf("MAX"),setOf("MAX"),true);assertTrue(plan.candidates.isEmpty())
        val immersive=PortableQuality.plan(TasteAuthoring.preferences(quality="immersive_preferred"),"LOSSLESS",setOf("LOSSLESS"),setOf("LOSSLESS"),true);assertEquals(listOf("LOSSLESS"),immersive.candidates);assertTrue(immersive.unsupported)
    }
    @Test fun restoredPendingEvidenceIsValidatedAndNeverSilentlyRepaired() {
        val a=FakePhaseD();val s=MemoryResources();dReady(s);val mapping=MappingEngine(a,s,resourceCaps);mapping.pullPage()
        mapping.prepare(MappingIntent(youtube,tido,0),"provider",testSource{true},true)
        val name="phase-d/mapping/pending/${youtube.id}";val row=s.data.getValue(partitionA to Resource.LIBRARY)
        val original=row.getValue(name);val bad=ExactJson.encode(JsonValue.Obj(ExactJson.parse(original).objectFields()+("accountToken" to ExactJson.text("synthetic"))))
        row[name]=bad;val count=a.calls.size
        rejected<ProtocolFailure>{mapping.pushOne(youtube,"provider",testSource{true})};assertEquals(bad,row[name]);assertEquals(count,a.calls.size)
        val history=HistoryEngine(a,s,resourceCaps,now={1000});a.handler={_,_,_->resourceResponse(historyPage(emptyList()))};history.pullPage();val e=event();history.enqueue(e,testSource{true})
        val eventName="phase-d/history/pending/${e.id}";val current=s.data.getValue(partitionA to Resource.LIBRARY);val raw=current.getValue(eventName)
        current[eventName]=ExactJson.encode(JsonValue.Obj(ExactJson.parse(raw).objectFields()+("state" to ExactJson.text("acked"))))
        rejected<ProtocolFailure>{history.events()};assertNotNull(current[eventName]);assertEquals(2,a.calls.size)
    }

}
