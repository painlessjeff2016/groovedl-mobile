package org.groovedl.server

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PhaseCCorrectionsStorageTest {
    private fun context():Context {
        val base=InstrumentationRegistry.getInstrumentation().targetContext;val root=File(base.noBackupFilesDir,"c-corrections-"+UUID.randomUUID()).apply{mkdirs()}
        return object:ContextWrapper(base){override fun getNoBackupFilesDir()=root}
    }
    private val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","synthetic","00000000-0000-4000-8000-000000000011")
    private val fresh=p.copy(generation="00000000-0000-4000-8000-000000000099")
    private val caps=Capabilities("0.4.5-draft","0.8.9-alpha.6",false,Resource.entries.associate{it.path to it.budget},20971520,
        listOf("revision_journals","tombstones","quarantine_projection","taste_preferences_v1","structured_errors").associateWith{true},listOf(1,2,3,4,5,6))
    private fun record(key:String="track:one",revision:Long=7)=RemoteRecord(key,"track",revision,false,ExactJson.obj("title" to ExactJson.text("Fixture")))
    private fun page(records:List<RemoteRecord>,after:Long=0)=ExactJson.obj("changes" to JsonValue.Arr(records.map{it.json()}),"cursor" to jlong(records.lastOrNull()?.revision?:after),"has_more" to jbool(false))
    private class Access(override val partition:PartitionKey):ResourceAccess {
        var handler:(Resource,String,ByteArray?)->JsonValue={_,path,_->ExactJson.obj("changes" to JsonValue.Arr(emptyList()),"cursor" to jlong(path.substringAfter("after=").toLong()),"has_more" to jbool(false))}
        override fun check(){}
        override fun commit(block:()->Unit)=block()
        override fun freeze(){}
        override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?)=ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(partition.deployment),"X-GrooveDL-Generation" to listOf(partition.generation)),bytes(handler(resource,path,body)))
    }
    @Test fun oldAndNewNamespacesCommitOrRollbackAsOneWriterSnapshot() {
        val c=context()
        try {
            SQLiteResourceStorage(c).use{s->
                try{s.transaction(fresh,Resource.LIBRARY,{it()}){t->t.put("recursive","must roll back");s.transaction(p,Resource.FAVOURITES,{it()}){it.put("bad","nested")}};fail()}catch(_:StorageFailure){}
                try{s.transaction(fresh,Resource.LIBRARY,{throw StaleSession()}){t->t.put("cursor","1");t.at(p,Resource.FAVOURITES).put("cursor","15")};fail()}catch(_:StaleSession){}
            }
            SQLiteResourceStorage(c).use{s->s.transaction(fresh,Resource.LIBRARY,{it()}){t->
                assertNull(t.get("recursive"));assertNull(t.at(p,Resource.FAVOURITES).get("bad"));assertNull(t.get("cursor"));assertNull(t.at(p,Resource.FAVOURITES).get("cursor"));assertEquals(0L,t.partitionVersion);assertEquals(0L,t.at(p,Resource.FAVOURITES).partitionVersion)
                t.put("cursor","1");t.at(fresh,Resource.SONGS).put("cursor","2");t.at(p,Resource.FAVOURITES).put("cursor","15")
            }}
            SQLiteResourceStorage(c).use{s->s.transaction(fresh,Resource.LIBRARY,{it()}){t->
                assertEquals("1",t.get("cursor"));assertEquals("2",t.at(fresh,Resource.SONGS).get("cursor"));assertEquals("15",t.at(p,Resource.FAVOURITES).get("cursor"));assertEquals(1L,t.partitionVersion);assertEquals(1L,t.at(p,Resource.FAVOURITES).partitionVersion)
            }}
        }finally{c.noBackupFilesDir.deleteRecursively()}
    }
    @Test fun delayedPrePushPageCannotSatisfyNativeRefreshAfterReopen() {
        val c=context();val access=Access(p)
        try {
            SQLiteResourceStorage(c).use{s->
                val e=ResourceEngine(access,s,caps);e.bootstrap(4)
                e.prepare(Resource.FAVOURITES,ApprovedResourceIntent(UUID.randomUUID().toString(),1,"track:one","track",false,ExactJson.obj("title" to ExactJson.text("Local")))){true}
                access.handler={_,_,body->if(body!=null)ExactJson.obj("results" to JsonValue.Arr(listOf(ExactJson.obj("key" to ExactJson.text("track:one"),"status" to ExactJson.text("applied"),"revision" to jlong(7)))))else {
                    e.pushOne(Resource.FAVOURITES);page(emptyList())
                }}
                try{e.pullPage(Resource.FAVOURITES);fail()}catch(_:ProtocolFailure){}
            }
            SQLiteResourceStorage(c).use{s->val e=ResourceEngine(access,s,caps)
                assertEquals(0L,e.cursor(Resource.FAVOURITES));assertFalse(e.bootstrapComplete())
                access.handler={r,path,_->page(if(r==Resource.FAVOURITES)listOf(record())else emptyList(),path.substringAfter("after=").toLong())}
                assertTrue(e.bootstrap(4));assertEquals(7L,e.cursor(Resource.FAVOURITES))
            }
        }finally{c.noBackupFilesDir.deleteRecursively()}
    }
    @Test fun malformedOrSensitiveRetainedRecoveryBaselinesStayBlockedAfterReopen() {
        for(scope in listOf(p,fresh)) {
            val c=context();val access=Access(fresh)
            try {
                val raw=if(scope==p)ExactJson.encode(RemoteRecord("track:one","track",15,false,ExactJson.obj("title" to ExactJson.text("Fixture"),"token" to ExactJson.text("private-fixture"))).json())else ExactJson.encode(record("other",1).json())
                SQLiteResourceStorage(c).use{s->
                    s.transaction(p,Resource.FAVOURITES,{it()}){it.put("remote/track:one",ExactJson.encode(record(revision=15).json()))}
                    val g=GenerationRecovery(p,access,s,caps);g.begin(true);g.bootstrap(4)
                    s.transaction(scope,Resource.FAVOURITES,{it()}){it.put("remote/track:one",raw)}
                }
                SQLiteResourceStorage(c).use{s->
                    try{GenerationRecovery(p,access,s,caps).review();fail()}catch(e:ProtocolFailure){assertFalse(e.toString().contains("private-fixture"))}
                    s.transaction(fresh,Resource.LIBRARY,{it()}){t->assertNull(t.get("stage-promoted"));assertEquals(raw,t.at(scope,Resource.FAVOURITES).get("remote/track:one"))}
                }
            }finally{c.noBackupFilesDir.deleteRecursively()}
        }
    }
    @Test fun actualAtomicFileRevisionLockCoversNativeCommitWithoutCrossManagerGap() {
        val c=context();val alias="groovedl.server.c-correction."+UUID.randomUUID();val keys=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val file=File(c.noBackupFilesDir,"credential")
        val a=AtomicCredentialVault(PrivateAtomicBlob(file),AndroidCredentialCipher(alias));val b=AtomicCredentialVault(PrivateAtomicBlob(file),AndroidCredentialCipher(alias))
        val credential=ServerCredential(ServerIdentity(p,"fixture-device"),BearerToken.parse("a".repeat(64)))
        val entered=CountDownLatch(1);val resume=CountDownLatch(1);val pool=Executors.newFixedThreadPool(2)
        try {
            assertTrue(a.save(0,credential));var revoke=false
            SQLiteResourceStorage(c){if(it=="before-commit"&&revoke){revoke=false;assertTrue(b.save(1,null))}}.use{s->
                s.transaction(p,Resource.FAVOURITES,{it()}){it.put("cursor","7")};revoke=true
                try{s.transaction(p,Resource.FAVOURITES,{commit->a.withRevision(1){commit()}}){it.put("cursor","8")};fail()}catch(_:StaleSession){}
            }
            assertTrue(a.save(2,credential))
            val committed=pool.submit {
                SQLiteResourceStorage(c).use{s->s.transaction(p,Resource.FAVOURITES,{commit->a.withRevision(3){entered.countDown();check(resume.await(10,TimeUnit.SECONDS));commit()}}){assertEquals("7",it.get("cursor"));it.put("cursor","9")}}
            }
            assertTrue(entered.await(10,TimeUnit.SECONDS));val disabled=pool.submit<Boolean>{b.save(3,null)}
            try{disabled.get(100,TimeUnit.MILLISECONDS);fail("Revocation crossed the native fence")}catch(_:java.util.concurrent.TimeoutException){}
            resume.countDown();committed.get(10,TimeUnit.SECONDS);assertTrue(disabled.get(10,TimeUnit.SECONDS))
            SQLiteResourceStorage(c).use{s->s.transaction(p,Resource.FAVOURITES,{it()}){assertEquals("9",it.get("cursor"))}}
            assertFalse(a.header().enabled)
        }finally{resume.countDown();pool.shutdownNow();keys.deleteEntry(alias);c.noBackupFilesDir.deleteRecursively()}
    }
    @Test fun recoveryEvidenceLeaseSpansUnchangedFileVaultWaitNativeCommitAndReopen() {
        for(operation in listOf("review","promotion")) {
            val c=context();val alias="groovedl.server.recovery-evidence."+UUID.randomUUID()
            val vault=AtomicCredentialVault(PrivateAtomicBlob(File(c.noBackupFilesDir,"evidence-vault")),AndroidCredentialCipher(alias))
            val local=OwnedRecoveryEvidence(ExactJson.text("L1"));val pool=Executors.newFixedThreadPool(3)
            val checked=CountDownLatch(1);val resume=CountDownLatch(1);val held=CountDownLatch(1);val release=CountDownLatch(1);val editing=CountDownLatch(1)
            val order=java.util.Collections.synchronizedList(mutableListOf<String>())
            try {
                assertTrue(vault.save(0,ServerCredential(ServerIdentity(fresh,"fixture-device"),BearerToken.parse("a".repeat(64)))))
                var armed=false
                val access=object:ResourceAccess by Access(fresh) {
                    override fun commit(afterWait:()->Unit,block:()->Unit) {
                        afterWait();val pause=armed
                        if(pause){checked.countDown();check(resume.await(10,TimeUnit.SECONDS))}
                        vault.withRevision(1){block();if(pause)order.add("C commit")}
                    }
                }
                var expectedOld:Map<String,String> = emptyMap()
                fun retained(s:ResourceStorage)=s.transaction(p,Resource.FAVOURITES,{it()}){t->t.names("").associateWith{t.get(it)!!}}
                SQLiteResourceStorage(c).use{s->
                    val old=ResourceEngine(Access(p),s,caps);old.bootstrap(4)
                    old.prepare(Resource.FAVOURITES,ApprovedResourceIntent(UUID.randomUUID().toString(),1,"track:one","track",false,ExactJson.obj("title" to ExactJson.text("Pending")))){true}
                    val g=GenerationRecovery(p,access,s,caps,local);g.begin(true);g.bootstrap(4);val review=g.review()
                    expectedOld=retained(s);armed=true
                    val committed=pool.submit {
                        if(operation=="promotion")g.approve(review,true)else assertEquals(review.digest,g.review().digest)
                    }
                    assertTrue(checked.await(10,TimeUnit.SECONDS))
                    val holder=pool.submit{vault.withRevision(1){held.countDown();check(release.await(10,TimeUnit.SECONDS))}}
                    assertTrue(held.await(10,TimeUnit.SECONDS));resume.countDown()
                    val edit=pool.submit{editing.countDown();local.replace(ExactJson.text("L2"));order.add("local edit")}
                    assertTrue(editing.await(10,TimeUnit.SECONDS))
                    try{edit.get(150,TimeUnit.MILLISECONDS);fail("Evidence edit crossed $operation lease")}catch(_:java.util.concurrent.TimeoutException){}
                    assertFalse(committed.isDone)
                    release.countDown();holder.get(10,TimeUnit.SECONDS);committed.get(10,TimeUnit.SECONDS);edit.get(10,TimeUnit.SECONDS);armed=false
                    assertEquals(listOf("C commit","local edit"),order.toList());assertEquals("L1",review.evidence.string())
                    if(operation=="review") {
                        try{g.approve(review,true);fail("Stale evidence approval")}catch(_:ProtocolFailure){}
                        s.transaction(fresh,Resource.LIBRARY,{it()}){assertNull(it.get("stage-promoted"))}
                        g.approve(g.review(),true)
                    }
                }
                SQLiteResourceStorage(c).use{s->
                    assertEquals(expectedOld,retained(s));assertTrue(expectedOld.keys.any{it.startsWith("wire/")})
                    s.transaction(fresh,Resource.LIBRARY,{it()}){t->assertEquals(t.get("stage-id"),t.get("stage-promoted"));assertNotNull(t.get("review-digest"));assertTrue(t.names("wire/").isEmpty())}
                }
                assertEquals(1L,vault.header().revision);assertTrue(vault.header().enabled)
            }finally{release.countDown();resume.countDown();pool.shutdownNow();KeyStore.getInstance("AndroidKeyStore").apply{load(null);deleteEntry(alias)};c.noBackupFilesDir.deleteRecursively()}
        }
    }

}
