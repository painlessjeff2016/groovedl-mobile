package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ResourceEngineTest {
    @Test fun bootstrapAllJournalsBeforeUploadAndNeverUseList() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s)
        rejected<ProtocolFailure>{e.prepare(Resource.FAVOURITES,approved()){true}}
        assertTrue(e.bootstrap(4));assertEquals(4,a.calls.size);assertTrue(a.calls.all{it.second.endsWith("/changes?after=0")})
        e.prepare(Resource.FAVOURITES,approved()){true};assertEquals(1,e.retained(Resource.FAVOURITES).size)
        assertTrue(a.calls.none{it.second=="/api/v1/favourites"})
    }
    @Test fun thousandsOfRecordsArePagedWithoutCapAndCursorIsIndependent() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s)
        a.handler={r,path,_->val after=path.substringAfter("after=").toLong();if(r==Resource.FAVOURITES){val values=((after+1)..minOf(after+200,2400)).map{fav("t:$it",it)};resourceResponse(page(values,after,after+200<2400))}else resourceResponse(page(emptyList(),after))}
        assertTrue(e.bootstrap(20));assertEquals(2400L,e.cursor(Resource.FAVOURITES));assertNotNull(e.view(Resource.FAVOURITES,"t:2400").remote)
        assertEquals(2400,s.data.getValue(partitionA to Resource.FAVOURITES).keys.count{it.startsWith("remote/")})
    }
    @Test fun pageAndCursorRollbackBeforeCommitAndSurviveAfterCommitLoss() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s)
        a.handler={_,_,_->resourceResponse(page(listOf(fav())))}
        s.beforeCommit={throw StorageFailure()}
        rejected<StorageFailure>{e.pullPage(Resource.FAVOURITES)};assertTrue(s.data.isEmpty())
        s.beforeCommit=null;s.afterCommit={throw StorageFailure()}
        rejected<StorageFailure>{e.pullPage(Resource.FAVOURITES)};s.afterCommit=null
        val reopened=engine(a,s);assertEquals(1L,reopened.cursor(Resource.FAVOURITES));assertNotNull(reopened.view(Resource.FAVOURITES,"track:one").remote)
        rejected<ProtocolFailure>{reopened.pullPage(Resource.FAVOURITES)};assertEquals(1L,reopened.cursor(Resource.FAVOURITES))
    }
    @Test fun localIntentAndBaselineSurviveRemoteApplicationWithoutOutboxLoop() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4)
        val intent=approved();e.prepare(Resource.FAVOURITES,intent){true}
        a.handler={_,_,_->resourceResponse(page(listOf(fav(title="Remote"))))};e.pullPage(Resource.FAVOURITES)
        val v=e.view(Resource.FAVOURITES,"track:one");assertEquals("Remote",v.remote!!.metadata.objectFields().string("title"));assertEquals(1,v.intents.size)
        val wire=v.intents.single().objectFields();assertSame(JsonValue.Null,wire.required("base"));assertEquals(0L,wire.required("mutation").objectFields().long("base_revision"))
        assertEquals("Local",wire.required("mutation").objectFields().required("metadata").objectFields().string("title"))
    }
    @Test fun lostResponseRetryIsExactAndConflictsAfterInterveningMutation() {
        val a=FakeResourceAccess();val s=MemoryResources();var now=10000L;val e=engine(a,s){now};e.bootstrap(4);val intent=approved();e.prepare(Resource.FAVOURITES,intent){true}
        var first:ByteArray?=null
        a.handler={_,_,body->first=body!!.clone();throw TransportFailure()}
        assertEquals(PushProgress.RETRY_LATER,e.pushOne(Resource.FAVOURITES))
        now+=1000
        val reopened=engine(a,s){now}
        a.handler={_,_,body->assertArrayEquals(first,body);resourceResponse(ExactJson.obj("results" to JsonValue.Arr(listOf(ExactJson.obj("key" to ExactJson.text(intent.key),"status" to ExactJson.text("conflict"),"current" to fav(rev=77,title="Intervening").json())))))}
        assertEquals(PushProgress.ACKNOWLEDGED,reopened.pushOne(Resource.FAVOURITES))
        assertEquals(0L,reopened.cursor(Resource.FAVOURITES));val retained=reopened.retained(Resource.FAVOURITES).single().objectFields();assertEquals("conflict",retained.string("state"));assertEquals(77L,retained.required("server").objectFields().long("revision"));assertSame(JsonValue.Null,retained.required("base"))
        rejected<ProtocolFailure>{reopened.pushOne(Resource.FAVOURITES)} // requires re-pull, never rebase
    }
    @Test fun newLocalWorkCannotChangeAnUncertainBatchAfterResponseLoss() {
        val a=FakeResourceAccess();val s=MemoryResources();var now=10000L;val e=engine(a,s){now};e.bootstrap(4)
        e.prepare(Resource.FAVOURITES,approved("z")){true};var sent:ByteArray?=null
        a.handler={_,_,body->sent=body!!.clone();throw TransportFailure()};e.pushOne(Resource.FAVOURITES)
        e.prepare(Resource.FAVOURITES,approved("a")){true};now+=1000
        a.handler={_,_,body->assertArrayEquals(sent,body);resourceResponse(applied(body!!,"unchanged"))}
        assertEquals(PushProgress.ACKNOWLEDGED,engine(a,s){now}.pushOne(Resource.FAVOURITES))
        val all=e.retained(Resource.FAVOURITES).map{it.objectFields()};assertEquals(1,all.count{it.string("state")=="ready"});assertEquals(1,all.count{it.string("state")=="acked"})
    }
    @Test fun mixedResultsAreAtomicAndPushRevisionNeverAdvancesCursor() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4)
        for(k in listOf("a","b","c"))e.prepare(Resource.FAVOURITES,approved(k)){true}
        a.handler={_,_,body->val m=array(ExactJson.parse(body!!).objectFields().required("changes"));resourceResponse(ExactJson.obj("results" to JsonValue.Arr(m.mapIndexed{i,v->val k=v.objectFields().required("key");if(i==2)ExactJson.obj("key" to k,"status" to ExactJson.text("conflict"),"current" to JsonValue.Null)else ExactJson.obj("key" to k,"status" to ExactJson.text(if(i==0)"applied"else"unchanged"),"revision" to jlong(9007199254740993))}))) }
        e.pushOne(Resource.FAVOURITES);val retained=e.retained(Resource.FAVOURITES).map{it.objectFields()};assertEquals(listOf("acked","acked","conflict"),retained.map{it.string("state")});assertEquals(0L,e.cursor(Resource.FAVOURITES))
        assertTrue(retained.all{it.required("intent")!==JsonValue.Null})
    }
    @Test fun malformedFinalItemCannotPartiallyAcknowledgeBatch() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4)
        for(k in listOf("a","b"))e.prepare(Resource.FAVOURITES,approved(k)){true}
        a.handler={_,_,body->val good=applied(body!!).objectFields().required("results") as JsonValue.Arr;resourceResponse(ExactJson.obj("results" to JsonValue.Arr(good.items.dropLast(1)+ExactJson.obj("key" to ExactJson.text("wrong"),"status" to ExactJson.text("applied"),"revision" to jlong(4)))))}
        assertEquals(PushProgress.STOPPED,e.pushOne(Resource.FAVOURITES));assertTrue(e.retained(Resource.FAVOURITES).all{it.objectFields().string("state")=="stopped"});assertEquals(0L,e.cursor(Resource.FAVOURITES))
    }
    @Test fun ackFailureBeforeCommitReplaysWithoutLosingIntent() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4);e.prepare(Resource.FAVOURITES,approved()){true}
        a.handler={_,_,body->s.beforeCommit={throw StorageFailure()};resourceResponse(applied(body!!))}
        rejected<StorageFailure>{e.pushOne(Resource.FAVOURITES)};s.beforeCommit=null
        assertEquals("sending",e.retained(Resource.FAVOURITES).single().objectFields().string("state"))
        val reopened=engine(a,s);rejected<ProtocolFailure>{reopened.recoverInterrupted(Resource.FAVOURITES,false)};reopened.recoverInterrupted(Resource.FAVOURITES,true)
        a.handler={_,_,body->resourceResponse(applied(body!!,"unchanged"))};assertEquals(PushProgress.ACKNOWLEDGED,reopened.pushOne(Resource.FAVOURITES))
        assertEquals("acked",reopened.retained(Resource.FAVOURITES).single().objectFields().string("state"))
    }
    @Test fun restoredSensitiveWireStateCannotBeSentOrProjectedForRecovery() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4);val intent=approved();e.prepare(Resource.FAVOURITES,intent){true}
        val key="wire/${intent.operation}";val raw=ExactJson.parse(s.data.getValue(partitionA to Resource.FAVOURITES).getValue(key)).objectFields()
        val mutated=raw.required("mutation").objectFields()+ ("metadata" to ExactJson.obj("title" to ExactJson.text("Fixture"),"token" to ExactJson.text("private-fixture")))
        s.data.getValue(partitionA to Resource.FAVOURITES)[key]=ExactJson.encode(JsonValue.Obj(raw+("mutation" to JsonValue.Obj(mutated))))
        val calls=a.calls.size
        rejected<ProtocolFailure>{e.pushOne(Resource.FAVOURITES)};assertEquals(calls,a.calls.size)
        rejected<ProtocolFailure>{e.retained(Resource.FAVOURITES)};rejected<ProtocolFailure>{e.view(Resource.FAVOURITES,intent.key)}
        assertTrue(s.data.getValue(partitionA to Resource.FAVOURITES).getValue(key).contains("private-fixture")) // retained, never exported
    }
    @Test fun staleSourceAndForeignPartitionsNeverPrepare() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4)
        rejected<ProtocolFailure>{e.prepare(Resource.FAVOURITES,approved()){false}}
        val b=FakeResourceAccess(partitionA.copy(account="other"));val other=engine(b,s)
        rejected<ProtocolFailure>{other.prepare(Resource.FAVOURITES,approved()){true}}
        assertTrue(other.retained(Resource.FAVOURITES).isEmpty());assertTrue(e.retained(Resource.FAVOURITES).isEmpty())
    }
    @Test fun immutableSourceMappingCannotBeReissuedWithAnotherWireId() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4);val i=approved();e.prepare(Resource.FAVOURITES,i){true};e.prepare(Resource.FAVOURITES,i){true}
        val changed=ApprovedResourceIntent(UUID.randomUUID().toString(),1,i.key,i.kind,false,i.metadata,i.sourceOperation)
        rejected<ProtocolFailure>{e.prepare(Resource.FAVOURITES,changed){true}};assertEquals(1,e.retained(Resource.FAVOURITES).size)
    }
    @Test fun scopeResetDuringResponseOrStorageWaitCannotApply() {
        for(point in listOf("response","storage")) {
            val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s)
            a.handler={_,_,_->if(point=="response")a.active=false else s.beforeCommit={a.active=false};resourceResponse(page(listOf(fav())))}
            rejected<StaleSession>{e.pullPage(Resource.FAVOURITES)};assertTrue(s.data.isEmpty())
        }
    }
    @Test fun delayedAcknowledgementCannotAffectNewEpoch() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4);e.prepare(Resource.FAVOURITES,approved()){true}
        a.handler={_,_,body->a.active=false;resourceResponse(applied(body!!))}
        rejected<StaleSession>{e.pushOne(Resource.FAVOURITES)}
        val current=engine(FakeResourceAccess(),s)
        assertEquals("sending",current.retained(Resource.FAVOURITES).single().objectFields().string("state"));assertEquals(0L,current.cursor(Resource.FAVOURITES))
    }
    @Test fun implicitSelectionClearAndQuarantineAreJournalRecords() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s)
        val profile=RemoteRecord("p","profile",1,false,JsonValue.Null,true)
        val selection=RemoteRecord("active","selection",2,false,ExactJson.obj("profile_key" to JsonValue.Null))
        a.handler={_,_,_->resourceResponse(page(listOf(profile,selection)))};e.pullPage(Resource.PROFILES)
        assertTrue(e.view(Resource.PROFILES,"p").remote!!.quarantined);assertSame(JsonValue.Null,e.view(Resource.PROFILES,"active").remote!!.metadata.objectFields().required("profile_key"))
    }
    @Test fun twoPartitionsWithSameKeysAndRevisionsRemainIndependent() {
        val s=MemoryResources()
        for(account in listOf("A","B")) {
            val a=FakeResourceAccess(partitionA.copy(account=account));val e=engine(a,s)
            a.handler={_,_,_->resourceResponse(page(listOf(fav(title=account))),a.partition)};e.pullPage(Resource.FAVOURITES)
        }
        for(account in listOf("A","B")){val e=engine(FakeResourceAccess(partitionA.copy(account=account)),s);assertEquals(account,e.view(Resource.FAVOURITES,"track:one").remote!!.metadata.objectFields().string("title"))}
    }
    @Test fun delayedDuplicatePageCannotOverwriteTheCommittedPage() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);var nested=false
        a.handler={_,_,_->if(!nested){nested=true;e.pullPage(Resource.FAVOURITES)};resourceResponse(page(listOf(fav())))}
        rejected<ProtocolFailure>{e.pullPage(Resource.FAVOURITES)}
        assertEquals(1L,e.cursor(Resource.FAVOURITES));assertNotNull(e.view(Resource.FAVOURITES,"track:one").remote)
    }
    @Test fun explicitConflictReconciliationRequiresCurrentReviewedRemoteAndNewIntent() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4);val original=approved();e.prepare(Resource.FAVOURITES,original){true}
        val remote=fav(rev=7,title="Remote")
        a.handler={_,_,_->resourceResponse(ExactJson.obj("results" to JsonValue.Arr(listOf(ExactJson.obj("key" to ExactJson.text(original.key),"status" to ExactJson.text("conflict"),"current" to remote.json())))))}
        e.pushOne(Resource.FAVOURITES)
        a.handler={_,_,_->resourceResponse(page(listOf(remote)))};e.bootstrap(4)
        val next=approved(title="Reviewed resolution")
        rejected<ProtocolFailure>{e.reconcile(Resource.FAVOURITES,original.operation,next,remote.json(),false){true}}
        rejected<ProtocolFailure>{e.reconcile(Resource.FAVOURITES,original.operation,next,JsonValue.Null,true){true}}
        e.reconcile(Resource.FAVOURITES,original.operation,next,remote.json(),true){true}
        val all=e.retained(Resource.FAVOURITES).map{it.objectFields()}
        assertEquals(2,all.size);assertEquals(next.operation,all.single{it.string("state")=="conflict"}.string("resolved_by"))
        assertEquals(7L,all.single{it.string("state")=="ready"}.required("mutation").objectFields().long("base_revision"))
    }
    @Test fun fullTwentyMiBResponseBoundaryIsRawUtf8IncludingEnvelope() {
        val a=FakeResourceAccess();val encoded=bytes(page(emptyList()));val headers=resourceResponse(page(emptyList())).headers
        a.handler={_,_,_->ServerResponse(200,headers,encoded+ByteArray(20971520-encoded.size){32})}
        assertEquals(0L,ResourceAdapter(Resource.FAVOURITES,a,resourceCaps).changes(0).cursor)
        a.handler={_,_,_->ServerResponse(200,headers,encoded+ByteArray(20971521-encoded.size){32})}
        rejected<ProtocolFailure>{ResourceAdapter(Resource.FAVOURITES,a,resourceCaps).changes(0)}
    }
    @Test fun authoringSourceIsRecheckedAtFinalCommitAfterStorageWait() {
        val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4);var valid=true
        s.beforeCommit={valid=false}
        rejected<ProtocolFailure>{e.prepare(Resource.FAVOURITES,approved()){valid}}
        s.beforeCommit=null;assertTrue(e.retained(Resource.FAVOURITES).isEmpty())
    }
    private fun error(status:Int,p:PartitionKey=partitionA):ServerResponse {
        val pair=when(status){507->"response_budget_exceeded" to "Response exceeds budget; split mutation batch. No mutations committed.";413->"body_too_large" to "Request body exceeds limit.";429->"rate_limited" to "Retry with bounded backoff.";403->"forbidden" to "Operation forbidden.";else->"internal_error" to "Synchronization request failed."}
        return resourceResponse(ExactJson.obj("error" to ExactJson.obj("code" to ExactJson.text(pair.first),"message" to ExactJson.text(pair.second))),p,status)
    }
    @Test fun budgetFailureSplitsFrozenBatchAndSingleItemStops() {
        for(status in listOf(507,413)) {
            val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s);e.bootstrap(4);for(k in listOf("a","b"))e.prepare(Resource.FAVOURITES,approved(k)){true}
            a.handler={_,_,_->error(status)};assertEquals(PushProgress.SPLIT,e.pushOne(Resource.FAVOURITES));assertEquals(PushProgress.STOPPED,e.pushOne(Resource.FAVOURITES));assertEquals(0L,e.cursor(Resource.FAVOURITES))
            val states=e.retained(Resource.FAVOURITES).map{it.objectFields().string("state")};assertTrue("stopped" in states&&"ready" in states)
        }
    }
    @Test fun retryAfterAndNetworkBackoffAreDurableAndBounded() {
        val a=FakeResourceAccess();val s=MemoryResources();var now=10000L;val e=engine(a,s){now};e.bootstrap(4);e.prepare(Resource.FAVOURITES,approved()){true}
        a.handler={_,_,_->error(429)};assertEquals(PushProgress.RETRY_LATER,e.pushOne(Resource.FAVOURITES));val calls=a.calls.size
        assertEquals(PushProgress.EMPTY,engine(a,s){now}.pushOne(Resource.FAVOURITES));assertEquals(calls,a.calls.size)
        a.handler={_,_,_->throw TransportFailure()}
        repeat(4){now+=1000;e.pushOne(Resource.FAVOURITES)}
        assertEquals("stopped",e.retained(Resource.FAVOURITES).single().objectFields().string("state"));assertEquals(PushProgress.EMPTY,e.pushOne(Resource.FAVOURITES))
    }
    @Test fun responseIdentityContentTypeAndBudgetFailuresNeverAdvanceCursor() {
        for(mode in listOf("identity","duplicate","cache","content","large")) {
            val a=FakeResourceAccess();val s=MemoryResources();val e=engine(a,s)
            a.handler={_,_,_->val r=resourceResponse(page(listOf(fav())));when(mode){
                "identity"->ServerResponse(200,r.headers+("X-GrooveDL-Generation" to listOf(deviceB)),r.body)
                "duplicate"->ServerResponse(200,r.headers+("X-GrooveDL-Generation" to listOf(generation,generation)),r.body)
                "cache"->ServerResponse(200,r.headers-"Cache-Control",r.body)
                "content"->ServerResponse(200,r.headers+("Content-Type" to listOf("text/plain")),r.body)
                else->ServerResponse(200,r.headers,ByteArray(20971521))
            }}
            if(mode in listOf("identity","duplicate"))rejected<ResourceReset>{e.pullPage(Resource.FAVOURITES)}else rejected<ProtocolFailure>{e.pullPage(Resource.FAVOURITES)}
            assertTrue(s.data.values.none{it.containsKey("cursor")})
        }
    }
}
