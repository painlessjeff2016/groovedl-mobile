package org.groovedl.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhaseDSourceTest {
    private val p=PartitionKey(ServerOrigin.parse("https://example.test"),"00000000-0000-4000-8000-000000000010","synthetic-D","00000000-0000-4000-8000-000000000011")
    private fun caps()=Capabilities.parse(ExactJson.parse(InstrumentationRegistry.getInstrumentation().context.assets.open("phase-d/capabilities-response.json").use{it.readBytes()}))
    private inner class Access:ResourceAccess {
        override val partition=p
        override fun check(){}
        override fun commit(block:()->Unit)=block()
        override fun freeze(){}
        override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?)=response()
        override fun exchangeD(route:PhaseDRoute,after:Long?,body:ByteArray?)=response()
        private fun response()=ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(p.deployment),"X-GrooveDL-Generation" to listOf(p.generation)),"{\"changes\":[],\"cursor\":0,\"has_more\":false}".toByteArray())
    }
    @Test fun qualifiedHistoryReservationIsExplicitImmutableAndCrossAccountSafeAfterReopen() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val db=LocalMusicDatabase(c);val scope=db.partition(p);val id=uuid();val row=Row("track","Opaque:ABC","Original","Artist")
            db.recordHistory(scope,id,row,1000,30000,null);val local=db.get(scope,"history",id)!!;val outbox=db.outbox(scope)
            SQLiteResourceStorage(c).use{store->
                val history=HistoryEngine(Access(),store,caps(),now={1000})
                val bridge=IsolatedHistorySource(db,scope)
                try{bridge.prepare(history,id,local.revision,MediaRef("tido","track",row.id),false);fail()}catch(_:UserError){}
                bridge.prepare(history,id,local.revision,MediaRef("tido","track",row.id),true)
                assertEquals(id,history.events().single().id);assertEquals(outbox,db.outbox(scope))
                try{bridge.prepare(history,id,local.revision,MediaRef("tido","track","Other"),true);fail()}catch(_:UserError){}
            }
            db.close();val reopened=LocalMusicDatabase(c)
            SQLiteResourceStorage(c).use{store->val h=HistoryEngine(Access(),store,caps(),now={1000});IsolatedHistorySource(reopened,scope).prepare(h,id,local.revision,MediaRef("tido","track",row.id),true);assertEquals(1,h.events().size);assertEquals(id,h.events().single().id)}
            val other=p.copy(account="other");val unowned=LocalMusicDatabase.UNOWNED
            reopened.recordHistory(unowned,id,row,1000,30000,null)
            val event=ListeningEvent.measured(id,reopened.installationId(),MediaRef("tido","track",row.id),1000,30000,null)
            try{reopened.reserveHistorySource(unowned,id,1,other,event,true);fail("Cross-account reownership") }catch(_:UserError){}
            assertEquals(outbox,reopened.outbox(scope));reopened.close()
        }finally{c.dispose()}
    }
    @Test fun portableDraftLeaseNeverReadsProviderPrivateProfileOrQueues() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val db=LocalMusicDatabase(c);val scope=db.partition(p);val before=c.getSharedPreferences("private_account",0).all
            db.saveLibrary(scope,"favorites",listOf(Row("track","id","Title")))
            LocalPortableDrafts(db,scope,p).withLease{read->assertFalse(ExactJson.encode(read()).contains("private_account"));assertEquals(1,(read() as JsonValue.Arr).items.size)}
            assertEquals(before,c.getSharedPreferences("private_account",0).all);assertTrue(db.library(scope,"queue").isEmpty());db.close()
        }finally{c.dispose()}
    }
}
