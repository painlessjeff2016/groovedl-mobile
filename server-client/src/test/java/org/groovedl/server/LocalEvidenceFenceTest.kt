package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class LocalEvidenceFenceTest {
    private class SourceOwner:ReviewedSource {
        private val lock=Any();private var current=true
        fun edit()=synchronized(lock){current=false}
        override fun <T> withLease(block:(()->Boolean)->T):T=synchronized(lock){block{current}}
    }
    /** Pause AFTER final local read, then contend for the SAME enabled vault revision. */
    @Test fun sameRevisionVaultWaitSerializesEvidenceEditAfterPromotionAndReview() {
        for(operation in listOf("promotion","review")) {
            val local=OwnedRecoveryEvidence(ExactJson.text("L1"))
            race(operation,{access,store->
                // Retain actual old pending intent and baseline, not only an empty stage.
                val old=engine(FakeResourceAccess(),store);old.bootstrap(4);old.prepare(Resource.FAVOURITES,approved()){true}
                val oldBytes=store.data.filterKeys{it.first==partitionA}.mapValues{it.value.toMap()}
                val g=GenerationRecovery(partitionA,access,store,resourceCaps,local)
                g.begin(true);g.bootstrap(4);val review=g.review()
                val frozenBytes=store.data.filterKeys{it.first==partitionA}.mapValues{it.value.toMap()}
                assertTrue(oldBytes.isNotEmpty())
                val body:()->Unit = {
                    if(operation=="promotion")g.approve(review,true) else {
                        val refreshed=g.review();assertEquals(review.digest,refreshed.digest)
                        assertTrue(StructuralJson.equal(review.evidence,refreshed.evidence))
                    }
                    assertEquals(frozenBytes,store.data.filterKeys{it.first==partitionA}.mapValues{it.value.toMap()})
                    assertEquals("L1",review.evidence.string())
                }
                body
            },{local.replace(ExactJson.text("L2"))})
            local.withLease{assertEquals("L2",it().string())}
        }
    }
    @Test fun sameRevisionVaultWaitSerializesSourceEditAfterPrepareAndReconcile() {
        for(operation in listOf("prepare","reconcile")) {
            val owner=SourceOwner()
            race(operation,{access,store->
                val e=ResourceEngine(access,store,resourceCaps);e.bootstrap(4)
                val previous=approved();val next=approved(op=java.util.UUID.randomUUID().toString())
                var remote:JsonValue=JsonValue.Null
                if(operation=="reconcile") {
                    e.prepare(Resource.FAVOURITES,previous,owner)
                    val row=store.data.getValue(access.partition to Resource.FAVOURITES)
                    val name="wire/${previous.operation}";val wire=ExactJson.parse(row.getValue(name)).objectFields()
                    remote=fav(rev=7).json()
                    store.transaction(access.partition,Resource.FAVOURITES,{it()}){t->
                        t.put(name,ExactJson.encode(JsonValue.Obj(wire+mapOf("state" to ExactJson.text("conflict"),"server" to remote))))
                        t.put("remote/track:one",ExactJson.encode(remote))
                    }
                }
                { ->
                    if(operation=="prepare")e.prepare(Resource.FAVOURITES,next,owner)
                    else e.reconcile(Resource.FAVOURITES,previous.operation,next,remote,true,owner)
                }
            },{owner.edit()})
        }
    }
    private fun race(operation:String,setup:(ResourceAccess,MemoryResources)->(()->Unit),edit:()->Unit) {
        val server=SyntheticServer();if(operation in setOf("promotion","review"))server.generationValue="00000000-0000-4000-8000-000000000099"
        val vault=AtomicCredentialVault(MemoryBlob(),TestCipher())
        val manager=ServerSessionManager(vault,server);manager.login(origin,deployment,true,input)
        val managed=manager.isolatedResourceAccess();val store=MemoryResources()
        val checked=CountDownLatch(1);val resumeCheck=CountDownLatch(1);val acquired=CountDownLatch(1);val releaseVault=CountDownLatch(1)
        val editAttempt=CountDownLatch(1);val order=Collections.synchronizedList(mutableListOf<String>())
        var armed=false;var commits=0
        val access=object:ResourceAccess by managed {
            override fun commit(afterWait:()->Unit,block:()->Unit) {
                val pause=armed && ++commits==if(operation in setOf("prepare","reconcile"))2 else 1
                managed.commit({afterWait();if(pause){checked.countDown();check(resumeCheck.await(10,TimeUnit.SECONDS))}}, {
                    block();if(pause)order.add("commit")
                })
            }
        }
        server.hook={r->if(Resource.entries.any{r.path.startsWith("/api/v1/"+it.path)})resourceResponse(page(emptyList()),access.partition)else null}
        val operationBody=setup(access,store);armed=true
        val pool=Executors.newFixedThreadPool(3)
        try {
            val commit=pool.submit{operationBody()}
            assertTrue(checked.await(10,TimeUnit.SECONDS))
            val held=pool.submit{vault.withRevision(1){acquired.countDown();check(releaseVault.await(10,TimeUnit.SECONDS))}}
            assertTrue(acquired.await(10,TimeUnit.SECONDS))
            resumeCheck.countDown() // The local callback has completed; shared vault is still held.
            val writer=pool.submit{editAttempt.countDown();edit();order.add("edit")}
            assertTrue(editAttempt.await(10,TimeUnit.SECONDS))
            try{writer.get(150,TimeUnit.MILLISECONDS);fail("Local edit crossed $operation lease")}catch(_:TimeoutException){}
            assertFalse(commit.isDone)
            releaseVault.countDown();held.get(10,TimeUnit.SECONDS);commit.get(10,TimeUnit.SECONDS);writer.get(10,TimeUnit.SECONDS)
            assertEquals(listOf("commit","edit"),order.toList());assertEquals(1L,vault.header().revision);assertTrue(vault.header().enabled)
        }finally{releaseVault.countDown();resumeCheck.countDown();pool.shutdownNow()}
    }
    @Test fun editBeforeLeaseRejectsApprovalAndPreservesExactPendingAndStageEvidence() {
        val store=MemoryResources();val old=engine(FakeResourceAccess(),store);old.bootstrap(4);old.prepare(Resource.FAVOURITES,approved()){true}
        val fresh=partitionA.copy(generation="00000000-0000-4000-8000-000000000099");val access=FakeResourceAccess(fresh)
        val local=OwnedRecoveryEvidence(ExactJson.text("L1"));val g=GenerationRecovery(partitionA,access,store,resourceCaps,local)
        g.begin(true);g.bootstrap(4);val review=g.review();val retained=store.data.mapValues{it.value.toMap()}
        local.replace(ExactJson.text("L2"));rejected<ProtocolFailure>{g.approve(review,true)}
        assertEquals(retained,store.data);assertEquals("L1",review.evidence.string())
        g.approve(g.review(),true) // Positive: fresh explicit review with unchanged evidence.
    }
    @Test fun ownedEvidenceDetachesCallerValuesAndRejectsReentrantEdits() {
        val values=linkedMapOf("note" to ExactJson.text("L1"));val local=OwnedRecoveryEvidence(JsonValue.Obj(values))
        values["note"]=ExactJson.text("mutated outside owner")
        var escaped:(()->JsonValue)?=null
        local.withLease{read->
            escaped=read
            assertEquals("L1",read().objectFields().string("note"))
            rejected<ProtocolFailure>{local.replace(ExactJson.text("reentrant"))}
            rejected<ProtocolFailure>{local.withLease{fail("Recursive lease")}}
        }
        rejected<ProtocolFailure>{escaped!!()}
        local.replace(ExactJson.text("L2"));local.withLease{
            rejected<ProtocolFailure>{escaped!!()}
            assertEquals("L2",it().string())
        }
    }
}
