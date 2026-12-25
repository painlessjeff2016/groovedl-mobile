package org.groovedl.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/** Offline synthetic data only. ABI uses accepted F methods so the same test seeds the F overlay. */
@RunWith(AndroidJUnit4::class)
class PhaseGUpgradeTest {
    @Test fun syntheticSeedOrVerify(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("org.groovedl.android.physicalpilot",context.packageName)
        val mode=InstrumentationRegistry.getArguments().getString("phaseGUpgrade")
        require(mode in setOf("seed","verify"))
        val file=File(context.noBackupFilesDir,"phase-g/upgrade.json");file.parentFile!!.mkdirs()
        val db=LocalMusicDatabase(context)
        fun checksum():String{
            val hash=MessageDigest.getInstance("SHA-256")
            android.database.sqlite.SQLiteDatabase.openDatabase(LocalMusicDatabase.file(context).absolutePath,null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use{sql->
                for(table in listOf("meta","partitions","records","entries","outbox","outbox_entries","sources","source_chunks","recovery","sqlite_sequence")){
                    val rows=sql.rawQuery("SELECT * FROM $table",null).use{c->buildList{while(c.moveToNext())add(ExactJson.encode(JsonValue.Arr((0 until c.columnCount).map{column->ExactJson.obj("type" to JsonValue.Num(c.getType(column).toString()),"value" to (if(c.isNull(column))JsonValue.Null else jsonText(if(c.getType(column)==android.database.Cursor.FIELD_TYPE_BLOB)android.util.Base64.encodeToString(c.getBlob(column),2)else c.getString(column))))})))}}.sorted()
                    for(row in listOf(table)+rows){val raw=row.toByteArray();hash.update(java.nio.ByteBuffer.allocate(4).putInt(raw.size).array());hash.update(raw)}
                }
            }
            return hash.digest().joinToString(""){"%02x".format(it)}
        }
        val partition=PartitionKey(ServerOrigin.parse("https://synthetic.invalid"),"00000000-0000-4000-8000-000000000010","G_SYNTHETIC_ACCOUNT","00000000-0000-4000-8000-000000000011")
        fun resourceChecksum():String {
            val hash=MessageDigest.getInstance("SHA-256")
            SQLiteResourceStorage(context).use{store->for(resource in Resource.entries)store.transaction(partition,resource,{it()}){tx->
                fun feed(value:String){val raw=value.toByteArray();hash.update(java.nio.ByteBuffer.allocate(4).putInt(raw.size).array());hash.update(raw)}
                feed(resource.path);hash.update(java.nio.ByteBuffer.allocate(8).putLong(tx.partitionVersion).array())
                for(name in tx.names("").sorted()){feed(name);feed(tx.get(name)!!)}
            }}
            return hash.digest().joinToString(""){"%02x".format(it)}
        }
        if(mode=="seed"){
            require(!file.exists()&&db.records(LocalMusicDatabase.UNOWNED,"library").isEmpty()){"Refuse existing data"}
            val rows=List(501){FavouriteProjection.catalogue(Row("track","G_SYNTHETIC_$it","G synthetic $it","Synthetic artist"))}
            db.saveLibrary(LocalMusicDatabase.UNOWNED,"favorites",rows)
            db.replace(LocalMusicDatabase.UNOWNED,"playlist","G_SYNTHETIC_PLAYLIST","{}",List(1001){LocalEntry(uuid(),rows[it%3].storageJson())})
            val id=uuid();db.recordHistory(LocalMusicDatabase.UNOWNED,id,rows.first(),1000,30000,null)
            val p=PartitionKey(ServerOrigin.parse("https://synthetic.invalid"),"00000000-0000-4000-8000-000000000010","G_SYNTHETIC_ACCOUNT","00000000-0000-4000-8000-000000000011")
            val scope=db.partition(p);db.saveLibrary(scope,"favorites",rows.take(2));db.syncCheckpoint(scope,null,jsonEncode(mapOf("consent" to JsonValue.Bool(false),"baseline" to JsonValue.Arr(emptyList()),"retained_oversized_fixture" to JsonValue.Str("G".repeat(2400000)))))
            db.reserveHistorySource(LocalMusicDatabase.UNOWNED,id,1,p,ListeningEvent.measured(id,db.installationId(),MediaRef("tido","track",rows.first().id),1000,30000,null),true)
            // Explicit fault-injected uncertain wire and quarantined marker, NOT real network proof.
            SQLiteResourceStorage(context).use{store->
                val access=object:ResourceAccess{
                    override val partition=p
                    override fun check(){}
                    override fun commit(block:()->Unit)=block()
                    override fun freeze(){}
                    override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?)=ServerResponse(200,mapOf("Content-Type" to listOf("application/json"),"Cache-Control" to listOf("no-store"),"X-GrooveDL-Deployment" to listOf(p.deployment),"X-GrooveDL-Generation" to listOf(p.generation)),"{\"changes\":[],\"cursor\":0,\"has_more\":false}".toByteArray())
                }
                val caps=Capabilities.parse(ExactJson.parse(InstrumentationRegistry.getInstrumentation().context.assets.open("phase-d/capabilities-response.json").use{it.readBytes()}))
                val engine=ResourceEngine(access,store,caps);check(engine.bootstrap(10));val op=db.latestFavouriteOperation(scope)!!;val wire=uuid()
                ReviewedResourceSource.review(db,scope,op.id).prepare(engine,Resource.FAVOURITES,ApprovedResourceIntent(wire,op.record.revision,"tido:track:G_SYNTHETIC_0","track",false,FavouriteProjection.metadata(rows.first()),op.id),true)
                store.transaction(p,Resource.FAVOURITES,{it()}){tx->
                    val raw=jsonObject(tx.get("wire/$wire")!!);val request=uuid();tx.put("wire/$wire",jsonEncode(raw+mapOf("state" to jsonText("sending"),"request" to jsonText(request),"attempts" to JsonValue.Num("1"))));tx.put("in-flight",request)
                    tx.put("remote/tido:track:G_QUARANTINED",ExactJson.encode(RemoteRecord("tido:track:G_QUARANTINED","track",1,false,JsonValue.Null,true).json()))
                }
            }
            val snapshot=db.snapshot(LocalMusicDatabase.UNOWNED,"library","favorites")!!
            file.writeText(JSONObject().put("schema",1).put("checksum",checksum()).put("resource_checksum",resourceChecksum()).put("history",id).put("occurrences",org.json.JSONArray(snapshot.second.map{it.id})).put("installation",db.installationId()).toString())
        }else{
            val old=JSONObject(file.readText());assertEquals(old.getString("checksum"),checksum());assertEquals(old.getString("resource_checksum"),resourceChecksum());assertEquals(old.getString("installation"),db.installationId())
            assertEquals(501,db.entries(LocalMusicDatabase.UNOWNED,"library","favorites").size);assertEquals(1001,db.entries(LocalMusicDatabase.UNOWNED,"playlist","G_SYNTHETIC_PLAYLIST").size)
            assertEquals(old.getJSONArray("occurrences").toString(),org.json.JSONArray(db.entries(LocalMusicDatabase.UNOWNED,"library","favorites").map{it.id}).toString())
            assertNotNull(db.get(LocalMusicDatabase.UNOWNED,"history",old.getString("history")))
        }
        db.close()
    }
}
