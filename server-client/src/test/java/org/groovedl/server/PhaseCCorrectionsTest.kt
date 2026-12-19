package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PhaseCCorrectionsTest {
    @Test fun delayedPrePushPagesCannotClearTheAcknowledgementRefreshAcrossReopen() {
        for(nonempty in listOf(false,true)) {
            val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4)
            val original=approved();e.prepare(Resource.FAVOURITES,original){true}
            a.handler={_,_,body->if(body!=null)resourceResponse(applied(body))else {
                assertEquals(PushProgress.ACKNOWLEDGED,e.pushOne(Resource.FAVOURITES))
                resourceResponse(page(if(nonempty)listOf(fav("older",2))else emptyList()))
            }}
            rejected<ProtocolFailure>{e.pullPage(Resource.FAVOURITES)}
            val reopened=engine(a,s);assertEquals(0L,reopened.cursor(Resource.FAVOURITES));assertFalse(reopened.bootstrapComplete())
            assertNull(reopened.view(Resource.FAVOURITES,"older").remote)
            rejected<ProtocolFailure>{reopened.prepare(Resource.FAVOURITES,approved("new")){true}}
            assertEquals("acked",reopened.retained(Resource.FAVOURITES).single().objectFields().string("state"))
            a.handler={r,_,_->resourceResponse(page(if(r==Resource.FAVOURITES)listOf(fav(rev=7))else emptyList()))}
            assertTrue(reopened.bootstrap(4));assertEquals(7L,reopened.cursor(Resource.FAVOURITES))
            reopened.prepare(Resource.FAVOURITES,approved()){true}
            assertEquals(7L,reopened.retained(Resource.FAVOURITES).map{it.objectFields()}.single{it.string("state")=="ready"}.required("mutation").objectFields().long("base_revision"))
        }
    }
    @Test fun incrementalPaginationBlocksNewPreparationAndClaimsUntilItsFinalPage() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4);e.prepare(Resource.FAVOURITES,approved("pending")){true}
        a.handler={_,_,_->resourceResponse(page(listOf(fav("a",1)),more=true))};assertFalse(e.pullPage(Resource.FAVOURITES))
        val reopened=engine(a,s);assertFalse(reopened.bootstrapComplete())
        rejected<ProtocolFailure>{reopened.prepare(Resource.FAVOURITES,approved("new")){true}}
        rejected<ProtocolFailure>{reopened.pushOne(Resource.FAVOURITES)}
        a.handler={_,_,_->resourceResponse(page(listOf(fav("b",3)),1))};assertTrue(reopened.pullPage(Resource.FAVOURITES));assertTrue(reopened.bootstrapComplete())
    }
    @Test fun admissionIsCheckedInsidePrepareAndSendClaimTransactions() {
        for(action in listOf("prepare","claim"))for(change in listOf("refresh","stage")) {
            val base=MemoryResources();var count=0;var injectAt=Int.MAX_VALUE
            val store=object:ResourceStorage {
                override fun <T> transaction(partition:PartitionKey,resource:Resource,finalCommit:((()->Unit)->Unit),work:(ResourceTransaction)->T):T {
                    count++
                    if(count==injectAt)base.transaction(partitionA,if(change=="refresh")Resource.SONGS else Resource.LIBRARY,{it()}) {
                        if(change=="refresh")it.put("needs-pull","1")else it.put("stage-id",UUID.randomUUID().toString())
                    }
                    return base.transaction(partition,resource,finalCommit,work)
                }
            }
            val a=FakeResourceAccess();val e=ResourceEngine(a,store,resourceCaps);e.bootstrap(4)
            if(action=="claim")e.prepare(Resource.FAVOURITES,approved()){true}
            val calls=a.calls.size;injectAt=count+if(action=="prepare")2 else 3
            rejected<ProtocolFailure>{if(action=="prepare")e.prepare(Resource.FAVOURITES,approved()){true}else e.pushOne(Resource.FAVOURITES)}
            assertEquals(calls,a.calls.size)
            if(action=="claim")assertEquals("ready",e.retained(Resource.FAVOURITES).single().objectFields().string("state"))
        }
    }
    @Test fun pullDuringAnActivePushCannotAdmitAnotherMutationOrClaim() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4);e.prepare(Resource.FAVOURITES,approved()){true}
        a.handler={_,_,body->if(body==null)resourceResponse(page(emptyList()))else {
            e.pullPage(Resource.FAVOURITES);assertFalse(e.bootstrap(4))
            rejected<ProtocolFailure>{e.prepare(Resource.FAVOURITES,approved("other")){true}}
            rejected<ProtocolFailure>{e.pushOne(Resource.FAVOURITES)}
            resourceResponse(applied(body))
        }}
        e.pushOne(Resource.FAVOURITES);assertFalse(e.bootstrapComplete());assertEquals(0L,e.cursor(Resource.FAVOURITES))
    }
    @Test fun successfulAcknowledgementsRespectFrozenBaseRevisionAtInt64Boundaries() {
        for(base in listOf(10L,Long.MAX_VALUE))for(status in listOf("applied","unchanged"))for(revision in listOf(1L,9L,10L,11L,Long.MAX_VALUE)) {
            val m=WireMutation("a","track",base,false,ExactJson.obj("title" to ExactJson.text("A")))
            val result=ExactJson.obj("results" to JsonValue.Arr(listOf(ExactJson.obj("key" to ExactJson.text("a"),"status" to ExactJson.text(status),"revision" to jlong(revision)))))
            if(if(status=="applied")revision>base else revision>=base)assertEquals(revision,MutationResult.parse(Resource.FAVOURITES,result,listOf(m)).single().revision)
            else rejected<ProtocolFailure>{MutationResult.parse(Resource.FAVOURITES,result,listOf(m))}
        }
    }
    @Test fun impossibleLastAcknowledgementLeavesEveryOriginalIntentUnacknowledged() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s)
        a.handler={r,_,_->resourceResponse(page(if(r==Resource.FAVOURITES)listOf(fav("a",10),fav("b",20))else emptyList()))};e.bootstrap(4)
        for(k in listOf("a","b"))e.prepare(Resource.FAVOURITES,approved(k)){true}
        val original=e.retained(Resource.FAVOURITES).map{it.objectFields().required("mutation")}
        a.handler={_,_,body->val rows=array(ExactJson.parse(body!!).objectFields().required("changes"));resourceResponse(ExactJson.obj("results" to JsonValue.Arr(rows.mapIndexed{i,v->val o=v.objectFields();ExactJson.obj("key" to o.required("key"),"status" to ExactJson.text("applied"),"revision" to jlong(if(i==0)21 else o.long("base_revision")))})))}
        assertEquals(PushProgress.STOPPED,e.pushOne(Resource.FAVOURITES));val after=engine(a,s).retained(Resource.FAVOURITES).map{it.objectFields()}
        assertTrue(after.all{it.string("state")=="stopped"&&it.required("server")===JsonValue.Null});assertEquals(original,after.map{it.required("mutation")});assertEquals(20L,e.cursor(Resource.FAVOURITES))
    }
    @Test fun restoredBaseIntentAndSourceMappingMismatchNeverTransmitsOrLosesEvidence() {
        for(kind in listOf("base-key","intent-key","intent-kind","intent-deleted","intent-metadata","intent-operation","source-map")) {
            val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s)
            a.handler={r,_,_->resourceResponse(page(if(r==Resource.FAVOURITES)listOf(fav(rev=10))else emptyList()))};e.bootstrap(4)
            val intent=approved();e.prepare(Resource.FAVOURITES,intent){true}
            val data=s.data.getValue(partitionA to Resource.FAVOURITES);val name="wire/${intent.operation}";val row=ExactJson.parse(data.getValue(name)).objectFields()
            if(kind=="source-map")data["source/${intent.sourceOperation}/${intent.key}"]=UUID.randomUUID().toString()
            else if(kind=="base-key")data[name]=ExactJson.encode(JsonValue.Obj(row+("base" to fav("foreign",10).json())))
            else {
                val field=kind.removePrefix("intent-");val value=when(field){"deleted"->jbool(true);"metadata"->ExactJson.obj("title" to ExactJson.text("Different"));"operation"->ExactJson.text(UUID.randomUUID().toString());"kind"->ExactJson.text("artist");else->ExactJson.text("foreign")}
                data[name]=ExactJson.encode(JsonValue.Obj(row+("intent" to JsonValue.Obj(row.required("intent").objectFields()+(field to value)))))
            }
            val before=data.toMap();val calls=a.calls.size
            rejected<ProtocolFailure>{engine(a,s).pushOne(Resource.FAVOURITES)}
            assertEquals(before,s.data.getValue(partitionA to Resource.FAVOURITES));assertEquals(calls,a.calls.size)
        }
    }
    private val fresh=partitionA.copy(generation="00000000-0000-4000-8000-000000000099")
    private fun recovery(s:MemoryResources=MemoryResources(),local:()->JsonValue={JsonValue.Null}):Triple<GenerationRecovery,FakeResourceAccess,MemoryResources> {
        val before=FakeResourceAccess();val oldEngine=engine(before,s)
        before.handler={r,_,_->resourceResponse(page(if(r==Resource.FAVOURITES)listOf(fav(rev=15))else emptyList()))};oldEngine.bootstrap(4)
        val next=FakeResourceAccess(fresh);next.handler={r,_,_->resourceResponse(page(if(r==Resource.FAVOURITES)listOf(fav(rev=1))else emptyList()),fresh)}
        val g=GenerationRecovery(partitionA,next,s,resourceCaps,faultEvidence(local));g.begin(true);g.bootstrap(4);return Triple(g,next,s)
    }
    @Test fun retainedOldAndNewRemoteValuesAreValidatedBeforeAnyRecoveryProjection() {
        for(scope in listOf(partitionA,fresh))for(kind in listOf("sensitive","missing","wrong-key","wrong-kind","bad-revision","null-metadata")) {
            val (g,_,s)=recovery();val review=g.review();val name="remote/track:one";val row=fav(rev=if(scope==fresh)1 else 15).json().objectFields()
            val changed=when(kind){
                "sensitive"->row+("metadata" to ExactJson.obj("title" to ExactJson.text("A"),"token" to ExactJson.text("private-fixture")))
                "missing"->row-"metadata";"wrong-key"->row+("key" to ExactJson.text("other"));"wrong-kind"->row+("kind" to ExactJson.text("preferences"));"bad-revision"->row+("revision" to JsonValue.Num("1.0"));else->row+("metadata" to JsonValue.Null)
            }
            val raw=ExactJson.encode(JsonValue.Obj(changed));s.data.getValue(scope to Resource.FAVOURITES)[name]=raw
            val error=rejected<ProtocolFailure>{g.review()};assertFalse(error.toString().contains("private-fixture"))
            rejected<ProtocolFailure>{g.approve(review,true)}
            assertEquals(raw,s.data.getValue(scope to Resource.FAVOURITES)[name]);assertNull(s.data.getValue(fresh to Resource.LIBRARY)["stage-promoted"])
        }
    }
    @Test fun evidenceChangingBetweenReadsCannotCreateAnIncoherentReview() {
        var calls=0;val (g,_,s)=recovery{ExactJson.text(if(++calls==1)"first"else"second")}
        rejected<ProtocolFailure>{g.review()};assertEquals(2,calls);assertNull(s.data.getValue(fresh to Resource.LIBRARY)["stage-promoted"])
    }
    @Test fun recoveryReviewDetachesEvidenceAndRevalidatesBeforeFinalPromotion() {
        val mutable=linkedMapOf<String,JsonValue>("note" to ExactJson.text("first"));val (g,_,s)=recovery{JsonValue.Obj(mutable)}
        val review=g.review();mutable["note"]=ExactJson.text("second")
        assertEquals("first",review.evidence.objectFields().string("note"));rejected<ProtocolFailure>{g.approve(review,true)}
        mutable["note"]=ExactJson.text("first")
        s.beforeCommit={mutable["note"]=ExactJson.text("last-moment")}
        rejected<ProtocolFailure>{g.approve(review,true)};s.beforeCommit=null
        assertNull(s.data.getValue(fresh to Resource.LIBRARY)["stage-promoted"])
    }
    @Test fun oldPartitionChangeOrStageAbortAtCommitRejectsPromotion() {
        for(change in listOf("old","abort")) {
            val (g,_,s)=recovery();val review=g.review();var once=true
            s.beforeCommit={if(once){once=false;s.transaction(if(change=="old")partitionA else fresh,if(change=="old")Resource.FAVOURITES else Resource.LIBRARY,{it()}) {
                if(change=="old")it.put("remote/track:one",ExactJson.encode(fav(rev=16).json()))else it.put("stage-aborted","1")
            }}}
            rejected<ProtocolFailure>{g.approve(review,true)};s.beforeCommit=null
            assertNull(s.data.getValue(fresh to Resource.LIBRARY)["stage-promoted"])
        }
    }
}
