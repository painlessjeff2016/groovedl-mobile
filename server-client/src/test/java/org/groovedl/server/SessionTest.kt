package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SessionTest {
    @Test fun newerDurableCooldownCannotBeClearedByAnOlderCachedDeadline() {
        for (laterSeconds in listOf("300", "600")) {
            val r=Rig();val a=r.manager();val b=r.manager()
            r.server.hook={req->if(req.path=="/api/v1/login")failure(429,"300")else null}
            rejected<ServerFailure>{login(a)}
            rejected<CooldownRequired>{login(b)} // Both managers observe the first durable version.
            r.now=301000
            r.server.hook={req->if(req.path=="/api/v1/login")failure(429,laterSeconds)else null}
            rejected<ServerFailure>{login(b)}
            val revision=r.vault.header().revision;val calls=r.server.calls.size
            assertEquals((laterSeconds.toLong()+1)*1000,rejected<CooldownRequired>{login(a)}.remainingMillis)
            assertEquals(revision,r.vault.header().revision);assertEquals(calls,r.server.calls.size)
        }
    }
    @Test fun cooldownClearCasCannotOverwriteConcurrentExtension() {
        val r=Rig();val initial=r.manager()
        r.server.hook={req->if(req.path=="/api/v1/login")failure(429)else null}
        rejected<ServerFailure>{login(initial)}
        val racing=object:CredentialVault by r.vault {
            override fun cooldown(expectedRevision:Long,origin:ServerOrigin,seconds:Long,operation:String):Boolean {
                if(seconds==0L)assertTrue(r.vault.cooldown(expectedRevision,origin,600))
                return r.vault.cooldown(expectedRevision,origin,seconds,operation)
            }
        }
        val a=ServerSessionManager(racing,r.server,MonotonicClock{r.now}){1}
        rejected<CooldownRequired>{login(a)};r.now=301000
        val calls=r.server.calls.size
        rejected<StaleSession>{login(a)}
        assertEquals(600L,r.vault.header().cooldowns[origin]);assertEquals(calls,r.server.calls.size)
        assertEquals(600000L,rejected<CooldownRequired>{login(a)}.remainingMillis)
    }
    @Test fun current401FreezesBeforePausedDisableAndRejectsConcurrentOperations() {
        val r=Rig();val m=r.manager();login(m);val previous=m.state.epoch
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val oldEntered=CountDownLatch(1);val oldRelease=CountDownLatch(1)
        r.server.hook={req->when(req.path){
            "/api/v1/devices"->{oldEntered.countDown();check(oldRelease.await(10,TimeUnit.SECONDS));null}
            "/api/v1/me"->failure(401)
            else->null
        }}
        r.blob.hook={entered.countDown();check(release.await(10,TimeUnit.SECONDS))}
        val pool=Executors.newFixedThreadPool(2)
        try {
            val old=pool.submit<Throwable?>{try{m.devices();null}catch(e:Throwable){e}}
            assertTrue(oldEntered.await(10,TimeUnit.SECONDS))
            val unauthorized=pool.submit<Throwable?>{try{m.verifySession();null}catch(e:Throwable){e}}
            assertTrue(entered.await(10,TimeUnit.SECONDS))
            assertEquals(AuthPhase.FROZEN,m.state.phase);assertNull(m.state.identity);assertTrue(m.state.epoch>previous)
            val calls=r.server.calls.size
            rejected<ExplicitActivationRequired>{m.devices()};assertEquals(calls,r.server.calls.size)
            oldRelease.countDown();assertTrue(old.get(10,TimeUnit.SECONDS) is StaleSession)
            release.countDown();assertTrue(unauthorized.get(10,TimeUnit.SECONDS) is ServerFailure)
            assertEquals(AuthPhase.SIGNED_OUT,m.state.phase);assertNull(r.vault.credential())
        }finally {release.countDown();oldRelease.countDown();pool.shutdownNow()}
    }
    private class Rig {
        val blob=MemoryBlob();val cipher=TestCipher();val vault=AtomicCredentialVault(blob,cipher)
        val server=SyntheticServer();var now=0L
        fun manager()=ServerSessionManager(vault,server,MonotonicClock{now}){1}
    }
    private fun login(m:ServerSessionManager)=m.login(origin,deployment,true,input)
    private fun otherIdentity(server:SyntheticServer){
        server.hook={r->
            val b=r.path=="/api/v1/login"&&ExactJson.parse(r.body!!).objectFields().string("username")=="Other"
            if(b)response(ExactJson.obj("token" to ExactJson.text("b".repeat(64)),"user_id" to ExactJson.text("opaque-B"),
                "device_id" to ExactJson.text(deviceB),"session_kind" to ExactJson.text("app"),"expires_at" to JsonValue.Null))
            else if(r.path=="/api/v1/me"&&r.headers["Authorization"]=="Bearer "+"b".repeat(64))
                response(ExactJson.obj("id" to ExactJson.text("opaque-B"),"device_id" to ExactJson.text(deviceB),
                    "username" to ExactJson.text("Other"),"role" to ExactJson.text("user")))
            else null
        }
    }
    @Test fun startupIsFrozenExplicitActivationAndNoResourceTransport() {
        val r=Rig();val m=r.manager();assertEquals(AuthPhase.FROZEN,m.state.phase);assertTrue(r.server.calls.isEmpty())
        rejected<ExplicitActivationRequired>{m.login(origin,deployment,false,input)};assertTrue(r.server.calls.isEmpty())
        val id=login(m);assertEquals("opaque-account-A",id.partition.account);assertFalse(m.liveSynchronizationAllowed)
        val restart=r.manager();assertEquals(AuthPhase.FROZEN,restart.state.phase)
        val count=r.server.calls.size
        rejected<ExplicitActivationRequired>{restart.activateStored(origin,deployment,false)};assertEquals(count,r.server.calls.size)
        assertEquals(id,restart.activateStored(origin,deployment,true));assertFalse(restart.liveSynchronizationAllowed)
        assertTrue(r.server.calls.none{it.path.endsWith("/sync")||it.path.contains("/changes")})
    }
    @Test fun stagedIdentityAndGenerationMismatchNeverPersist() {
        val r=Rig();r.server.hook={req->if(req.path=="/api/v1/me")response(ExactJson.obj("id" to ExactJson.text("wrong"),
            "device_id" to ExactJson.text(deviceA),"username" to ExactJson.text("Example"),"role" to ExactJson.text("user")))else null}
        val m=r.manager();rejected<ProtocolFailure>{login(m)};assertFalse(r.vault.header().enabled)
        val q=Rig();var datasets=0;q.server.hook={req->if(req.path=="/api/v1/dataset"&&++datasets==2)
            response(ExactJson.obj("deployment_id" to ExactJson.text(deployment),"generation" to ExactJson.text(deviceB)))else null}
        rejected<DatasetChanged>{login(q.manager())};assertFalse(q.vault.header().enabled)
    }
    @Test fun unknownContractAndWrongDeploymentPreventPasswordTransmission() {
        val r=Rig();r.server.capabilityValue=JsonValue.Obj(fixture("capabilities-response.json").objectFields()+("contract_version" to ExactJson.text("unknown")))
        rejected<UnsupportedContract>{login(r.manager())};assertTrue(r.server.calls.none{it.path=="/api/v1/login"})
        val q=Rig();rejected<DatasetChanged>{q.manager().login(origin,deviceB,true,input)}
        assertTrue(q.server.calls.none{it.body!=null})
    }
    @Test fun originAndGenerationReactivationStayPartitioned() {
        val r=Rig();val m=r.manager();login(m);val count=r.server.calls.size
        rejected<DatasetChanged>{m.activateStored(ServerOrigin.parse("https://other.test"),deployment,true)}
        assertEquals(count,r.server.calls.size)
        r.server.generationValue=deviceB
        rejected<DatasetChanged>{r.manager().activateStored(origin,deployment,true)}
        assertEquals(1,r.vault.header().owners.size)
    }
    @Test fun durableLogoutAndKeyLossRecoveryLeaveProviderDataAlone() {
        val providerSentinel=mutableMapOf("providerToken" to "provider-sentinel","music" to "unchanged")
        val r=Rig();val m=r.manager();login(m);r.cipher.lost=true
        val restart=r.manager();rejected<StorageFailure>{restart.activateStored(origin,deployment,true)}
        assertEquals(AuthPhase.STORAGE_BLOCKED,restart.state.phase)
        assertTrue(restart.recoverStorage());assertNull(r.vault.credential())
        assertTrue(r.vault.header().owners.isNotEmpty())
        assertEquals(mapOf("providerToken" to "provider-sentinel","music" to "unchanged"),providerSentinel)
    }
    @Test fun failedLogoutRetryAndRestartRequireFreshActivation() {
        val r=Rig();val m=r.manager();login(m);val count=r.server.calls.size
        r.blob.failBefore=true;assertFalse(m.logout(true).localComplete)
        assertEquals(AuthPhase.STORAGE_BLOCKED,m.state.phase);assertEquals(count,r.server.calls.size)
        assertFalse(m.recoverStorage());rejected<StorageFailure>{login(m)}
        r.blob.failBefore=false;assertTrue(m.recoverStorage());assertEquals(AuthPhase.SIGNED_OUT,m.state.phase)
        val restart=r.manager();assertEquals(AuthPhase.FROZEN,restart.state.phase);assertNull(r.vault.credential())
        login(restart);assertEquals(AuthPhase.AUTHENTICATED,restart.state.phase)
    }
    @Test fun activationFailureBeforeAndAfterRenameRecovers() {
        for(after in listOf(false,true)){
            val r=Rig();val m=r.manager();if(after)r.blob.failAfter=true else r.blob.failBefore=true
            rejected<StorageFailure>{login(m)};assertEquals(AuthPhase.STORAGE_BLOCKED,m.state.phase)
            r.blob.failAfter=false;r.blob.failBefore=false
            assertTrue(m.recoverStorage());assertNull(r.vault.credential());assertEquals(AuthPhase.SIGNED_OUT,m.state.phase)
            login(m);assertEquals(AuthPhase.AUTHENTICATED,m.state.phase)
        }
    }
    @Test fun current401DurablyDisablesAndKeepsOwnership() {
        val r=Rig();val m=r.manager();login(m)
        r.server.hook={req->if(req.path=="/api/v1/me")failure(401)else null}
        rejected<ServerFailure>{m.verifySession()};assertEquals(AuthPhase.SIGNED_OUT,m.state.phase)
        assertNull(r.vault.credential());assertEquals(1,r.vault.header().owners.size)
    }
    @Test fun logoutUnconfirmedIsNotRetriedOrQueued() {
        val r=Rig();val m=r.manager();login(m);var attempts=0
        r.server.hook={req->if(req.path=="/api/v1/logout"){attempts++;throw TransportFailure()}else null}
        val result=m.logout(true);assertTrue(result.localComplete);assertFalse(result.remoteRevocationConfirmed)
        assertEquals(1,attempts);assertNull(r.vault.credential())
        r.manager();assertEquals(1,attempts)
    }
    @Test fun cooldownPersistsAndCannotOverflowOrReplayPasswords() {
        val r=Rig();val m=r.manager();var passwordAttempts=0
        r.server.hook={req->if(req.path=="/api/v1/login"){passwordAttempts++;failure(429,"300")}else null}
        rejected<ServerFailure>{login(m)};assertEquals(1,passwordAttempts)
        rejected<CooldownRequired>{login(m)};assertEquals(1,passwordAttempts)
        val restart=r.manager();rejected<CooldownRequired>{login(restart)}
        r.now=301000;r.server.hook=null;login(restart);assertEquals(AuthPhase.AUTHENTICATED,restart.state.phase)
        val q=Rig();q.server.hook={req->if(req.path=="/api/v1/login")failure(429,"9".repeat(100))else null}
        val a=q.manager();rejected<ServerFailure>{login(a)}
        assertEquals(Long.MAX_VALUE,rejected<CooldownRequired>{login(a)}.remainingMillis)
    }
    @Test fun latestAttemptWinsAndStale401DoesNotClearNewLogin() {
        for(unauthorized in listOf(false,true)){
            val r=Rig();val m=r.manager();val entered=CountDownLatch(1);val release=CountDownLatch(1)
            otherIdentity(r.server);val fallback=r.server.hook
            r.server.hook={req->
                if(req.path=="/api/v1/me"&&req.headers["Authorization"]=="Bearer "+"a".repeat(64)){
                    entered.countDown();check(release.await(10,TimeUnit.SECONDS))
                    if(unauthorized)failure(401)else null
                }else fallback?.invoke(req)
            }
            val executor=Executors.newSingleThreadExecutor()
            try{
                val old=executor.submit<Throwable?>{try{login(m);null}catch(e:Throwable){e}}
                assertTrue(entered.await(10,TimeUnit.SECONDS))
                val newer=m.login(origin,deployment,true,LoginInput("Other","synthetic-password","Phone"))
                release.countDown();assertNotNull(old.get(10,TimeUnit.SECONDS))
                assertEquals(newer,m.state.identity);assertEquals("opaque-B",r.vault.credential()!!.identity.partition.account)
            }finally{release.countDown();executor.shutdownNow()}
        }
    }
    @Test fun logoutWhileCredentialCommitIsPausedCannotResurrect() {
        val r=Rig();val m=r.manager();val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val first=java.util.concurrent.atomic.AtomicBoolean(true)
        r.blob.hook={if(first.getAndSet(false)){entered.countDown();check(release.await(10,TimeUnit.SECONDS))}}
        val executor=Executors.newFixedThreadPool(2)
        try{
            val old=executor.submit<Throwable?>{try{login(m);null}catch(e:Throwable){e}}
            assertTrue(entered.await(10,TimeUnit.SECONDS))
            val out=executor.submit<LogoutOutcome>{m.logout(false)}
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
            while(m.state.epoch<2&&System.nanoTime()<deadline)Thread.yield()
            assertEquals(AuthPhase.FROZEN,m.state.phase)
            release.countDown();assertTrue(out.get(10,TimeUnit.SECONDS).localComplete)
            assertNotNull(old.get(10,TimeUnit.SECONDS));assertNull(r.vault.credential());assertEquals(AuthPhase.SIGNED_OUT,m.state.phase)
        }finally{release.countDown();executor.shutdownNow()}
    }
    @Test fun anotherManagersCredentialIsNeverClearedByStaleManager() {
        val r=Rig();val a=r.manager();login(a);val b=r.manager();otherIdentity(r.server)
        val id=b.login(origin,deployment,true,LoginInput("Other","synthetic-password","Phone"))
        rejected<StaleSession>{a.verifySession()}
        assertFalse(a.logout(false).localComplete);assertFalse(a.recoverStorage())
        assertEquals(id,r.vault.credential()!!.identity)
    }
    @Test fun failedCooldownRecoveryCannotClaimAnotherManagersCredential() {
        val r=Rig();val a=r.manager();login(a)
        r.server.hook={req->if(req.path=="/api/v1/me")failure(429)else null}
        r.blob.failBefore=true;rejected<ServerFailure>{a.verifySession()}
        assertEquals(AuthPhase.STORAGE_BLOCKED,a.state.phase)
        r.blob.failBefore=false;otherIdentity(r.server)
        val b=r.manager();val identity=b.login(origin,deployment,true,LoginInput("Other","synthetic-password","Phone"))
        assertFalse(a.recoverStorage());assertEquals(identity,r.vault.credential()!!.identity)
        assertEquals(AuthPhase.AUTHENTICATED,b.state.phase)
    }
    @Test fun oldRemoteLogoutCompletionCannotMutateNewLogin() {
        val r=Rig();val m=r.manager();login(m)
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        otherIdentity(r.server);val fallback=r.server.hook
        r.server.hook={req->if(req.path=="/api/v1/logout"){
            entered.countDown();check(release.await(10,TimeUnit.SECONDS));failure(401)
        }else fallback?.invoke(req)}
        val executor=Executors.newSingleThreadExecutor()
        try {
            val old=executor.submit<LogoutOutcome>{m.logout(true)}
            assertTrue(entered.await(10,TimeUnit.SECONDS))
            val newer=m.login(origin,deployment,true,LoginInput("Other","synthetic-password","Phone"))
            release.countDown();assertTrue(old.get(10,TimeUnit.SECONDS).remoteRevocationConfirmed)
            assertEquals(newer,m.state.identity);assertEquals(newer,r.vault.credential()!!.identity)
        }finally {release.countDown();executor.shutdownNow()}
    }
}
