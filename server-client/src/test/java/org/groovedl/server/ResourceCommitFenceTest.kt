package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ResourceCommitFenceTest {
    @Test fun anotherManagersDisableOrLoginDuringFinalWaitRejectsEveryOldScopeCommit() {
        for(action in listOf("disable","switch"))for(operation in listOf("prepare","page","ack","promotion")) {
            val server=SyntheticServer();val blob=MemoryBlob();val vault=AtomicCredentialVault(blob,TestCipher())
            val generationValue=if(operation=="promotion")"00000000-0000-4000-8000-000000000099"else generation
            server.generationValue=generationValue
            val a=ServerSessionManager(vault,server,MonotonicClock{0}){1};a.login(origin,deployment,true,input)
            val b=ServerSessionManager(vault,server,MonotonicClock{0}){1}
            val managed=a.isolatedResourceAccess();val p=managed.partition
            val entered=CountDownLatch(1);val resume=CountDownLatch(1);var pause=false
            val access=object:ResourceAccess by managed {
                override fun commit(afterWait:()->Unit,block:()->Unit) = managed.commit({
                    afterWait()
                    if(pause){pause=false;entered.countDown();check(resume.await(10,TimeUnit.SECONDS))}
                },block)
            }
            server.hook={request->
                when {
                    request.path=="/api/v1/login"&&ExactJson.parse(request.body!!).objectFields().string("username")=="Other"->response(ExactJson.obj("token" to ExactJson.text("b".repeat(64)),"user_id" to ExactJson.text("other-account"),"device_id" to ExactJson.text(deviceB),"session_kind" to ExactJson.text("app"),"expires_at" to JsonValue.Null))
                    request.path=="/api/v1/me"&&request.headers["Authorization"]=="Bearer "+"b".repeat(64)->response(ExactJson.obj("id" to ExactJson.text("other-account"),"device_id" to ExactJson.text(deviceB),"username" to ExactJson.text("Other"),"role" to ExactJson.text("user")))
                    Resource.entries.any{request.path.startsWith("/api/v1/"+it.path)}->{
                        if(request.method=="POST") { if(operation=="ack")pause=true;resourceResponse(applied(request.body!!),p) }
                        else {
                            val r=Resource.entries.single{request.path.startsWith("/api/v1/"+it.path)}
                            if(operation=="page"&&request.path.contains("favourites")&&armedPage)pause=true
                            resourceResponse(page(if(operation=="page"&&armedPage&&r==Resource.FAVOURITES)listOf(fav())else emptyList()),p)
                        }
                    }
                    else->null
                }
            }
            val store=MemoryResources();val e=ResourceEngine(access,store,resourceCaps)
            var recovery:GenerationRecovery?=null;var review:RecoveryReview?=null
            if(operation=="promotion") {
                recovery=GenerationRecovery(partitionA,access,store,resourceCaps);recovery.begin(true);recovery.bootstrap(4);review=recovery.review()
            }else e.bootstrap(4)
            if(operation=="ack")e.prepare(Resource.FAVOURITES,approved()){true}
            val before=store.data.mapValues{it.value.toMap()}
            if(operation=="promotion")pause=true
            armedPage=operation=="page"
            val pool=Executors.newSingleThreadExecutor()
            try {
                val future=pool.submit<Throwable?> {
                    try {
                        when(operation){
                            "prepare"->{var checks=0;e.prepare(Resource.FAVOURITES,approved()){if(++checks==3)pause=true;true}}
                            "page"->e.pullPage(Resource.FAVOURITES)
                            "ack"->e.pushOne(Resource.FAVOURITES)
                            else->recovery!!.approve(review!!,true)
                        };null
                    }catch(error:Throwable){error}
                }
                assertTrue("$action/$operation",entered.await(10,TimeUnit.SECONDS))
                if(action=="disable")assertTrue(b.logout(false).localComplete)else b.login(origin,deployment,true,LoginInput("Other","synthetic-password","Other phone"))
                resume.countDown();assertTrue("$action/$operation",future.get(10,TimeUnit.SECONDS) is StaleSession)
                rejected<StaleSession>{managed.commit{fail("Old manager committed after durable change")}}
                if(operation=="ack") {
                    val retained=engine(FakeResourceAccess(p),store).retained(Resource.FAVOURITES).single().objectFields()
                    assertEquals("sending",retained.string("state"));assertSame(JsonValue.Null,retained.required("server"))
                }else assertEquals("$action/$operation",before,store.data)
            }finally{resume.countDown();pool.shutdownNow();armedPage=false}
        }
    }
    private var armedPage=false

    @Test fun current401FreezesBeforeWaitingForAnotherManagersSharedVaultLock() {
        val server=SyntheticServer();val vault=AtomicCredentialVault(MemoryBlob(),TestCipher())
        val a=ServerSessionManager(vault,server);a.login(origin,deployment,true,input);val access=a.isolatedResourceAccess();val epoch=a.state.epoch
        val returned=CountDownLatch(1);val continueResponse=CountDownLatch(1)
        val holding=CountDownLatch(1);val release=CountDownLatch(1);val pool=Executors.newFixedThreadPool(2)
        server.hook={r->if(r.path.startsWith("/api/v1/favourites")){returned.countDown();check(continueResponse.await(10,TimeUnit.SECONDS));resourceResponse(ExactJson.obj(),status=401)}else null}
        try {
            val operation=pool.submit<Throwable?>{try{ResourceAdapter(Resource.FAVOURITES,access,resourceCaps).changes(0);null}catch(e:Throwable){e}}
            assertTrue(returned.await(10,TimeUnit.SECONDS)) // Initial dispatch check has completed.
            val held=pool.submit{vault.withRevision(1){holding.countDown();check(release.await(10,TimeUnit.SECONDS))}}
            assertTrue(holding.await(10,TimeUnit.SECONDS));continueResponse.countDown()
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
            while(a.state.epoch==epoch&&System.nanoTime()<deadline)Thread.yield()
            assertTrue(a.state.epoch>epoch);assertNull(a.state.identity);assertEquals(AuthPhase.FROZEN,a.state.phase)
            release.countDown();held.get(10,TimeUnit.SECONDS);assertTrue(operation.get(10,TimeUnit.SECONDS) is ServerFailure)
        }finally{release.countDown();continueResponse.countDown();pool.shutdownNow()}
    }
    @Test fun durableRevocationSerializesAfterAnAlreadyEnteredFinalCommit() {
        val server=SyntheticServer();val blob=MemoryBlob();val vault=AtomicCredentialVault(blob,TestCipher())
        val a=ServerSessionManager(vault,server);a.login(origin,deployment,true,input)
        val b=ServerSessionManager(vault,server);val access=a.isolatedResourceAccess()
        val entered=CountDownLatch(1);val resume=CountDownLatch(1);val pool=Executors.newFixedThreadPool(2)
        try {
            val commit=pool.submit {access.commit{entered.countDown();check(resume.await(10,TimeUnit.SECONDS))}}
            assertTrue(entered.await(10,TimeUnit.SECONDS))
            val disabled=pool.submit<Boolean>{b.logout(false).localComplete}
            // B may freeze its own memory immediately, but cannot change the shared file mid-commit.
            try{disabled.get(100,TimeUnit.MILLISECONDS);fail("Disable crossed the final fence")}catch(_:java.util.concurrent.TimeoutException){}
            resume.countDown();commit.get(10,TimeUnit.SECONDS);assertTrue(disabled.get(10,TimeUnit.SECONDS));assertFalse(vault.header().enabled)
            rejected<StaleSession>{access.commit{fail("Revoked commit")}}
        }finally{resume.countDown();pool.shutdownNow()}
    }
}
