package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ResourceSessionTest {
    private fun manager(server:SyntheticServer,vault:CredentialVault=AtomicCredentialVault(MemoryBlob(),TestCipher()))=ServerSessionManager(vault,server,MonotonicClock{0}){1}
    @Test fun productionGateRemainsClosedEvenAfterExplicitAuthentication() {
        val s=SyntheticServer();val m=manager(s)
        rejected<LiveSynchronizationDisabled>{m.resourceAccess()}
        m.login(origin,deployment,true,input)
        assertFalse(m.liveSynchronizationAllowed);rejected<LiveSynchronizationDisabled>{m.resourceAccess()}
        val access=m.isolatedResourceAccess();s.hook={r->if(r.path.startsWith("/api/v1/favourites")){
            assertEquals("Bearer "+"a".repeat(64),r.headers["Authorization"])
            assertEquals(deployment,r.headers["X-GrooveDL-Deployment"]);assertEquals(generation,r.headers["X-GrooveDL-Generation"])
            assertFalse(r.headers.containsKey("X-GrooveDL-Account"));assertFalse(r.headers.containsKey("Cookie"))
            resourceResponse(page(emptyList()))
        }else null}
        ResourceAdapter(Resource.FAVOURITES,access,resourceCaps).changes(0)
    }
    @Test fun resource429RetainsTheAcceptedDurableOriginCooldownAcrossManagers() {
        val s=SyntheticServer();val blob=MemoryBlob();val vault=AtomicCredentialVault(blob,TestCipher());val m=manager(s,vault)
        m.login(origin,deployment,true,input);val access=m.isolatedResourceAccess()
        s.hook={r->if(r.path.startsWith("/api/v1/favourites")) {
            val response=resourceResponse(ExactJson.obj("error" to ExactJson.obj("code" to ExactJson.text("rate_limited"),"message" to ExactJson.text("Retry with bounded backoff."))),status=429)
            ServerResponse(429,response.headers+("Retry-After" to listOf("600")),response.body)
        }else null}
        rejected<ServerFailure>{ResourceAdapter(Resource.FAVOURITES,access,resourceCaps).changes(0)}
        assertEquals(AuthPhase.FROZEN,m.state.phase);assertNull(m.state.identity);assertEquals(601L,vault.header().cooldowns[origin])
        val count=s.calls.size;val next=manager(s,vault)
        assertEquals(601000L,rejected<CooldownRequired>{next.login(origin,deployment,true,input)}.remainingMillis)
        assertEquals(count,s.calls.size)
    }
    @Test fun oldAccessCannotCompleteAfterLogoutOrFreshLogin() {
        for(mode in listOf("logout","login")) {
            val s=SyntheticServer();val m=manager(s);m.login(origin,deployment,true,input);val access=m.isolatedResourceAccess()
            val entered=CountDownLatch(1);val resume=CountDownLatch(1);val pool=Executors.newSingleThreadExecutor()
            try {
                s.hook={r->if(r.path.startsWith("/api/v1/favourites")){entered.countDown();check(resume.await(10,TimeUnit.SECONDS));resourceResponse(page(emptyList()))}else null}
                val future=pool.submit<Boolean>{try{ResourceAdapter(Resource.FAVOURITES,access,resourceCaps).changes(0);false}catch(_:StaleSession){true}}
                assertTrue(entered.await(10,TimeUnit.SECONDS))
                if(mode=="logout")m.logout(false)else m.login(origin,deployment,true,input)
                resume.countDown();assertTrue(future.get(10,TimeUnit.SECONDS))
            }finally{resume.countDown();pool.shutdownNow()}
        }
    }
    @Test fun resource401InvalidatesEpochBeforeDurableDisableWait() {
        val s=SyntheticServer();val blob=MemoryBlob();val vault=AtomicCredentialVault(blob,TestCipher());val m=manager(s,vault)
        m.login(origin,deployment,true,input);val access=m.isolatedResourceAccess();val epoch=m.state.epoch
        val entered=CountDownLatch(1);val resume=CountDownLatch(1);val pool=Executors.newSingleThreadExecutor()
        blob.hook={entered.countDown();check(resume.await(10,TimeUnit.SECONDS))}
        s.hook={r->if(r.path.startsWith("/api/v1/favourites"))resourceResponse(ExactJson.obj(),status=401)else null}
        try {
            val future=pool.submit<Boolean>{try{ResourceAdapter(Resource.FAVOURITES,access,resourceCaps).changes(0);false}catch(_:ServerFailure){true}}
            assertTrue(entered.await(10,TimeUnit.SECONDS));assertNull(m.state.identity);assertTrue(m.state.epoch>epoch);assertEquals(AuthPhase.FROZEN,m.state.phase)
            rejected<StaleSession>{access.commit{fail("stale commit")}}
            rejected<ExplicitActivationRequired>{m.isolatedResourceAccess()}
            resume.countDown();assertTrue(future.get(10,TimeUnit.SECONDS));assertNull(vault.credential())
        }finally{resume.countDown();blob.hook=null;pool.shutdownNow()}
    }
}
