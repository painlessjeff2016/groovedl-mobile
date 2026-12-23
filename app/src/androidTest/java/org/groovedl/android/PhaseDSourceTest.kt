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
    private fun sql(c:MusicFixtureContext,work:(android.database.sqlite.SQLiteDatabase)->Unit) {
        android.database.sqlite.SQLiteDatabase.openDatabase(LocalMusicDatabase.file(c).path,null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use(work)
    }
    private fun snapshot(c:MusicFixtureContext):List<String> = buildList {
        sql(c){db->for(table in listOf("meta","partitions","records","entries","outbox","outbox_entries","sources","source_chunks","recovery","sqlite_sequence"))db.rawQuery("SELECT * FROM $table",null).use{v->while(v.moveToNext())add(table+(0 until v.columnCount).map{if(v.getType(it)==android.database.Cursor.FIELD_TYPE_BLOB)android.util.Base64.encodeToString(v.getBlob(it),0)else v.getString(it)}.toString())}}
    }.sorted()
    private fun pending(c:MusicFixtureContext,scope:String,id:String,row:Row,heard:Long)=sql(c){db->db.execSQL("INSERT INTO meta VALUES(?,?)",arrayOf("listen-pending/$scope/$id",org.json.JSONObject().put("id",id).put("track",row.json()).put("at",1000).put("heard",heard).put("duration",org.json.JSONObject.NULL).put("context","fixture").toString()))}
    private fun quarantine(c:MusicFixtureContext,scope:String,id:String,payload:String)=sql(c){db->
        val source="unqualified-event/$scope/$id";val raw=payload.toByteArray();val hash=java.security.MessageDigest.getInstance("SHA-256").digest(raw).joinToString(""){"%02x".format(it)}
        db.execSQL("INSERT INTO sources VALUES(?,?)",arrayOf(source,hash));db.execSQL("INSERT INTO source_chunks VALUES(?,?,?,?)",arrayOf(source,hash,0,raw));db.execSQL("INSERT INTO recovery VALUES(?,?,?)",arrayOf(source,hash,"Synthetic conflicting reservation"))
    }
    @Test fun historyBridgeRejectsAllConflictingSourceSurfacesAndEveryDestinationReservation() {
        for(kind in listOf("source-pending","source-journal","source-quarantine","destination-pending-exact","destination-pending-conflict","destination-quarantine-exact","destination-quarantine-conflict","destination-record-exact","destination-record-conflict")) {
            val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
            try {
                var db=LocalMusicDatabase(c);val scope=db.partition(p);val source=LocalMusicDatabase.UNOWNED;val id=uuid();val row=Row("track","Opaque:ABC","Original","Artist")
                db.recordHistory(source,id,row,1000,30000,null);val record=db.get(source,"history",id)!!
                val changed=jsonEncode(jsonObject(record.payload)+( "heard_ms" to JsonValue.Num("30001")))
                when(kind) {
                    "source-pending"->pending(c,source,id,row,30001)
                    "source-journal"->sql(c){it.execSQL("INSERT INTO outbox(id,scope,collection,document,revision,payload,deleted) VALUES(?,?,'history',?,1,?,0)",arrayOf(uuid(),source,id,changed))}
                    "source-quarantine"->quarantine(c,source,id,changed)
                    else->when {
                        kind.startsWith("destination-pending")->pending(c,scope,id,row,if(kind.endsWith("exact"))30000 else 30001)
                        kind.startsWith("destination-quarantine")->quarantine(c,scope,id,if(kind.endsWith("exact"))record.payload else changed)
                        else->db.recordHistory(scope,id,row,1000,if(kind.endsWith("exact"))30000 else 30001,null)
                    }
                }
                db.close();val before=snapshot(c)
                repeat(2) {
                    db=LocalMusicDatabase(c)
                    SQLiteResourceStorage(c).use{store->val history=HistoryEngine(Access(),store,caps(),now={1000});try{IsolatedHistorySource(db,source).prepare(history,id,record.revision,MediaRef("tido","track",row.id),true);fail(kind)}catch(_:UserError){};assertNull(history.pending(id))}
                    db.close();assertEquals(kind,before,snapshot(c))
                }
            }finally{c.dispose()}
        }
    }
    @Test fun reservedHistoryIsRevalidatedUnderTheLeaseAndExactCrashResumeRemainsValid() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            var db=LocalMusicDatabase(c);val scope=db.partition(p);val id=uuid();val row=Row("track","Opaque:ABC","Original","Artist")
            db.recordHistory(scope,id,row,1000,30000,null);val record=db.get(scope,"history",id)!!
            val event=ListeningEvent.measured(id,db.installationId(),MediaRef("tido","track",row.id),1000,30000,null)
            db.reserveHistorySource(scope,id,record.revision,p,event,true);db.close();db=LocalMusicDatabase(c)
            SQLiteResourceStorage(c).use{store->val h=HistoryEngine(Access(),store,caps(),now={1000});IsolatedHistorySource(db,scope).prepare(h,id,record.revision,event.track,true);assertEquals(1,h.events().size)}
            // Corrupt a retained journal AFTER reservation, before the source lease.
            val changed=jsonEncode(jsonObject(record.payload)+( "heard_ms" to JsonValue.Num("30001")))
            sql(c){it.execSQL("UPDATE outbox SET payload=? WHERE scope=? AND collection='history' AND document=?",arrayOf(changed,scope,id))};val before=snapshot(c)
            SQLiteResourceStorage(c).use{store->val h=HistoryEngine(Access(),store,caps(),now={1000});try{IsolatedHistorySource(db,scope).prepare(h,id,record.revision,event.track,true);fail()}catch(_:UserError){};assertEquals(1,h.events().size)}
            assertEquals(before,snapshot(c));db.close()
        }finally{c.dispose()}
    }

    @Test fun knownQualifiedLegacyMigrationIsExplicitWhileAmbiguousRestoresStayLocal() {
        for(ambiguous in listOf(false,true)) {
            val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
            try {
                val row=Row("track","actual-legacy","Original")
                c.getSharedPreferences("library",0).edit().putString("listening_history",org.json.JSONArray().put(org.json.JSONObject().put("track",row.json()).put("at",1000).put("heardMs",1500)).toString()).commit()
                val db=LocalMusicDatabase(c);val scope=db.partition(p);val record=db.records(LocalMusicDatabase.UNOWNED,"history").single()
                if(ambiguous)sql(c){it.execSQL("UPDATE records SET payload=? WHERE scope=? AND collection='history' AND id=?",arrayOf(jsonEncode(jsonObject(record.payload)-"legacy_payload"),LocalMusicDatabase.UNOWNED,record.id))}
                SQLiteResourceStorage(c).use{store->val h=HistoryEngine(Access(),store,caps(),now={1000})
                    if(ambiguous){try{IsolatedHistorySource(db,LocalMusicDatabase.UNOWNED).prepare(h,record.id,record.revision,MediaRef("tido","track",row.id),true);fail()}catch(_:UserError){};assertTrue(h.events().isEmpty())}
                    else {IsolatedHistorySource(db,LocalMusicDatabase.UNOWNED).prepare(h,record.id,record.revision,MediaRef("tido","track",row.id),true);assertEquals("legacy_qualified",h.events().single().provenance);assertNull(h.events().single().duration)}
                };assertTrue(db.outbox(scope).isEmpty());assertNotNull(db.get(LocalMusicDatabase.UNOWNED,"history",record.id));db.close()
            }finally{c.dispose()}
        }
    }

}
