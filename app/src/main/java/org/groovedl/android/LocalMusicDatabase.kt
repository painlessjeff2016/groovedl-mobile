package org.groovedl.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.groovedl.server.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal fun uuid() = UUID.randomUUID().toString()
internal fun requireUuid(id:String) {if(!Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(id))throw UserError("Invalid local UUID")}
internal fun jsonObject(raw:String) = ExactJson.parse(raw).let { it as? JsonValue.Obj ?: throw UserError("Unsupported local record; original retained.") }.fields
internal fun jsonText(s:String)=JsonValue.Str(s)
internal fun jsonEncode(fields:Map<String,JsonValue>)=ExactJson.encode(JsonValue.Obj(fields))
internal fun Map<String,JsonValue>.text(k:String)=(get(k) as? JsonValue.Str)?.value ?: throw UserError("Invalid local field: $k")
internal fun Map<String,JsonValue>.number(k:String)=ExactJson.int64(get(k)?:throw UserError("Missing local field: $k"))

data class LocalEntry(val id:String, val payload:String)
data class LocalRecord(val scope:String,val collection:String,val id:String,val revision:Long,val payload:String,val deleted:Boolean)
data class PendingEdit(val id:String,val record:LocalRecord)
data class RecoveryItem(val source:String,val digest:String,val reason:String)

/** The only music transaction boundary. No bearer, active account, HTTP client or dispatcher. */
class LocalMusicDatabase(private val context:Context, private val checkpoint:(String)->Unit = {}) {
    companion object {
        const val UNOWNED="unowned"
        private const val VALUE_LIMIT=512*1024
        private val durableTables=listOf("meta","partitions","records","entries","outbox","outbox_entries","sources","source_chunks","recovery","sqlite_sequence")
        private val locks=ConcurrentHashMap<String,Any>()
        private val evidenceLeases=ThreadLocal.withInitial{mutableSetOf<String>()}
        private val handles=ConcurrentHashMap<String,MutableSet<SQLiteOpenHelper>>()
        fun file(context:Context)=File(context.noBackupFilesDir,"local-music-v1.sqlite")
        /** Explicit lifecycle shutdown; closes handles only, never changes any stored data. */
        internal fun closeOpenHandles(context:Context) {
            val path=file(context).absolutePath
            synchronized(locks.getOrPut(path){Any()}){handles.remove(path)?.forEach{it.close()}}
        }
    }
    private val lock=locks.getOrPut(file(context).absolutePath){Any()}
    private val helper=object:SQLiteOpenHelper(context,file(context).absolutePath,null,1,
        android.database.DatabaseErrorHandler { throw android.database.sqlite.SQLiteDatabaseCorruptException("Local database needs recovery; files retained.") }) {
        override fun onConfigure(db:SQLiteDatabase) {
            db.setForeignKeyConstraintsEnabled(true)
            db.execSQL("PRAGMA synchronous=FULL")
            db.rawQuery("PRAGMA busy_timeout=10000",null).use{it.moveToFirst()}
        }
        override fun onCreate(db:SQLiteDatabase) {
            db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY,value TEXT NOT NULL)")
            db.execSQL("CREATE TABLE partitions (id TEXT PRIMARY KEY,origin TEXT NOT NULL,deployment TEXT NOT NULL,account TEXT NOT NULL,generation TEXT NOT NULL,UNIQUE(origin,deployment,account,generation))")
            db.execSQL("CREATE TABLE records (scope TEXT NOT NULL,collection TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,payload TEXT NOT NULL,deleted INTEGER NOT NULL,PRIMARY KEY(scope,collection,id))")
            db.execSQL("CREATE TABLE entries (scope TEXT NOT NULL,collection TEXT NOT NULL,document TEXT NOT NULL,id TEXT NOT NULL,position INTEGER NOT NULL,payload TEXT NOT NULL,PRIMARY KEY(scope,collection,document,id))")
            db.execSQL("CREATE INDEX entry_order ON entries(scope,collection,document,position)")
            db.execSQL("CREATE TABLE outbox (sequence INTEGER PRIMARY KEY AUTOINCREMENT,id TEXT UNIQUE NOT NULL,scope TEXT NOT NULL,collection TEXT NOT NULL,document TEXT NOT NULL,revision INTEGER NOT NULL,payload TEXT NOT NULL,deleted INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE outbox_entries (operation TEXT NOT NULL,id TEXT NOT NULL,position INTEGER NOT NULL,payload TEXT NOT NULL,PRIMARY KEY(operation,id))")
            // BLOB snapshots are chunked: no CursorWindow-sized JSON/file limit or numeric rewriting.
            db.execSQL("CREATE TABLE sources (source TEXT NOT NULL,digest TEXT NOT NULL,PRIMARY KEY(source,digest))")
            db.execSQL("CREATE TABLE source_chunks (source TEXT NOT NULL,digest TEXT NOT NULL,position INTEGER NOT NULL,bytes BLOB NOT NULL,PRIMARY KEY(source,digest,position))")
            db.execSQL("CREATE TABLE recovery (source TEXT NOT NULL,digest TEXT NOT NULL,reason TEXT NOT NULL,PRIMARY KEY(source,digest,reason))")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) { throw UserError("Unsupported local database version; no data removed.") }
    }.apply { setWriteAheadLoggingEnabled(true) }
    private fun <T> transaction(finalCommit:((()->Unit)->Unit)={it()},block:(SQLiteDatabase)->T):T = synchronized(lock) {
        if(file(context).absolutePath in evidenceLeases.get())throw UserError("Cannot edit local evidence inside its review lease.")
        val db=helper.writableDatabase
        db.beginTransaction()
        var ended=false
        try { val result=block(db);checkpoint("before-commit");finalCommit { db.setTransactionSuccessful();db.endTransaction();ended=true };result }
        finally {if(!ended)db.endTransaction()}
    }
    fun copyFavourite(source:Pair<LocalRecord,List<LocalEntry>>,entry:String,scope:String,expected:Pair<LocalRecord,List<LocalEntry>>?,state:String?,finalCommit:((()->Unit)->Unit))=transaction(finalCommit){db->
        if(source.first.scope!=UNOWNED||source.first.collection!="library"||source.first.id !in setOf("favorites","artists","albums"))throw UserError("Unsupported local source; original retained.")
        val original=find(db,UNOWNED,"library",source.first.id)?.let{it to entries(db,UNOWNED,"library",source.first.id)}
        val target=find(db,scope,"library","favorites")?.let{it to entries(db,scope,"library","favorites")}
        if(original!=source||target!=expected||syncRead(db,scope)!=state||scope==UNOWNED||partitionKey(scope)==null)throw UserError("Source or destination changed; review again.")
        val item=source.second.single{it.id==entry};val row=Row.storageSaved(item.payload);FavouriteProjection.metadata(row)
        if(target?.second.orEmpty().any{Row.storageSaved(it.payload).key==row.key||it.id==item.id})throw UserError("Destination already contains this favourite; review conflicts explicitly.")
        write(db,scope,"library","favorites","{}",target?.second.orEmpty()+item)
    }
    fun removeFavourite(scope:String,expected:Pair<LocalRecord,List<LocalEntry>>,entry:String,state:String?,finalCommit:((()->Unit)->Unit))=transaction(finalCommit){db->
        val actual=find(db,scope,"library","favorites")?.let{it to entries(db,scope,"library","favorites")}
        if(scope==UNOWNED||partitionKey(scope)==null||actual!=expected||syncRead(db,scope)!=state||expected.second.none{it.id==entry})throw UserError("Owned occurrence changed; review again.")
        write(db,scope,"library","favorites",expected.first.payload,expected.second.filter{it.id!=entry})
    }
    fun adoptFavourites(expected:Pair<LocalRecord,List<LocalEntry>>,scope:String,state:String?,finalCommit:((()->Unit)->Unit))=transaction(finalCommit) {db->
        val source=find(db,UNOWNED,"library","favorites")?.let{it to entries(db,UNOWNED,"library","favorites")}
        if(source!=expected||syncRead(db,scope)!=state||scope==UNOWNED||partitionKey(scope)==null||find(db,scope,"library","favorites")!=null)throw UserError("Ownership evidence changed; original retained.")
        write(db,scope,"library","favorites",expected.first.payload,expected.second)
    }
    internal fun <T> withFavouriteOwner(scope:String,expected:Pair<LocalRecord,List<LocalEntry>>?,state:String?,block:(()->Boolean)->T):T=transaction {db->
        val current=find(db,scope,"library","favorites")?.let{it to entries(db,scope,"library","favorites")}
        if(current!=expected||syncRead(db,scope)!=state)throw UserError("Owned favourites or consent changed; review again.")
        val path=file(context).absolutePath;evidenceLeases.get().add(path)
        try{block{true}}finally{evidenceLeases.get().remove(path)}
    }
    fun syncSnapshot(scope:String,key:String):Pair<LocalRecord,List<LocalEntry>>?=transaction{db->
        val size=db.rawQuery("SELECT COALESCE(SUM(length(CAST(payload AS BLOB))+length(id)),0) FROM entries WHERE scope=? AND collection='library' AND document=?",arrayOf(scope,key)).use{it.moveToFirst();it.getLong(0)}
        if(size>32L*1024*1024)throw FavouriteReviewBudget()
        find(db,scope,"library",key)?.takeUnless{it.deleted}?.let{it to entries(db,scope,"library",key)}
    }
    fun syncCount(scope:String,key:String):Long=synchronized(lock){helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM entries WHERE scope=? AND collection='library' AND document=?",arrayOf(scope,key)).use{it.moveToFirst();it.getLong(0)}}
    private fun pendingEdit(db:SQLiteDatabase,scope:String,operation:String):PendingEdit?=db.rawQuery("SELECT id,scope,collection,document,revision,payload,deleted FROM outbox WHERE scope=? AND id=?",arrayOf(scope,operation)).use{c->if(!c.moveToFirst())null else PendingEdit(c.getString(0),LocalRecord(c.getString(1),c.getString(2),c.getString(3),c.getLong(4),c.getString(5),c.getInt(6)!=0))}
    fun operation(scope:String,id:String):PendingEdit?=synchronized(lock){pendingEdit(helper.readableDatabase,scope,id)}
    fun latestFavouriteOperation(scope:String):PendingEdit?=synchronized(lock){helper.readableDatabase.rawQuery("SELECT id FROM outbox WHERE scope=? AND collection='library' AND document='favorites' ORDER BY sequence DESC LIMIT 1",arrayOf(scope)).use{c->if(c.moveToFirst())pendingEdit(helper.readableDatabase,scope,c.getString(0))else null}}
    /** Immutable B-owned child decision. Originals/outbox snapshots are never rewritten.
     * Durable before C; a crash may leave an auditable unprepared child, never an orphan C source. */
    internal fun favouriteDecision(scope:String,expected:Pair<LocalRecord,List<LocalEntry>>?,state:String?,
        review:String,key:String,choice:String,evidence:String,finalCommit:((()->Unit)->Unit)):PendingEdit=transaction(finalCommit){db->
        if(scope==UNOWNED||partitionKey(scope)==null||choice !in setOf("keep-local","use-server"))throw UserError("Invalid owned decision.")
        val current=find(db,scope,"library","favorites")?.let{it to entries(db,scope,"library","favorites")}
        if(current!=expected||syncRead(db,scope)!=state)throw UserError("Decision source changed.")
        // Capture immutable lineage under this same B native writer, not before acquiring it.
        val parent=latestFavouriteOperation(scope)
        fun proof(items:List<LocalEntry>)=JsonValue.Arr(items.map{ExactJson.obj("id" to jsonText(it.id),"payload" to jsonText(it.payload))})
        val parentProof=parent?.let{ExactJson.obj("operation" to jsonText(it.id),"revision" to JsonValue.Num(it.record.revision.toString()),"payload" to jsonText(it.record.payload),"deleted" to JsonValue.Bool(it.record.deleted),"entries" to proof(outboxEntries(scope,it.id)))}?:JsonValue.Null
        val archiveEvidence=jsonEncode(jsonObject(evidence)+mapOf("archive_version" to JsonValue.Num("2"),"decision_key" to jsonText(key),"decision_choice" to jsonText(choice),"source_entries" to proof(current?.second.orEmpty()),"parent_source" to parentProof))
        val index="favourite-decision/$scope/$review/$choice/$key"
        val old=meta(db,index)
        if(old!=null){
            val child=pendingEdit(db,scope,old)?:throw UserError("Decision source missing.")
            val f=jsonObject(child.record.payload)
            if(sourceBytes(db,"favourite-decision/$scope/$old",f.text("evidence")).toString(Charsets.UTF_8)!=archiveEvidence)throw UserError("Immutable decision differs.")
            child
        }else{
            if(archiveEvidence.toByteArray().size>32*1024*1024)throw FavouriteReviewBudget()
            val id=uuid()
            val digest=archive(db,"favourite-decision/$scope/$id",archiveEvidence.toByteArray()).first
            val payload=jsonEncode(mapOf("parent" to (parent?.id?.let(::jsonText)?:JsonValue.Null),"review" to jsonText(review),"key" to jsonText(key),"choice" to jsonText(choice),"evidence" to jsonText(digest)))
            val revision=expected?.first?.revision?:1L
            db.execSQL("INSERT INTO outbox(id,scope,collection,document,revision,payload,deleted) VALUES(?,?,?,?,?,?,0)",arrayOf<Any>(id,scope,"reconciliation","favorites",revision,payload))
            db.execSQL("INSERT INTO outbox_entries SELECT ?,id,position,payload FROM entries WHERE scope=? AND collection='library' AND document='favorites'",arrayOf(id,scope))
            putMeta(db,index,id);pendingEdit(db,scope,id)!!
        }
    }
    internal fun decisionSource(scope:String,child:PendingEdit,expected:Pair<LocalRecord,List<LocalEntry>>?,state:String?):ReviewedSource=object:ReviewedSource {
        override fun <T> withLease(block:(()->Boolean)->T):T=withFavouriteOwner(scope,expected,state){valid->
            val actual=operation(scope,child.id)
            if(actual!=child||child.record.scope!=scope||child.record.collection!="reconciliation"||outboxEntries(scope,child.id)!=expected?.second.orEmpty())throw UserError("Owned reconciliation source changed.")
            val f=jsonObject(child.record.payload)
            val bytes=sourceBytes("favourite-decision/$scope/${child.id}",f.text("evidence"))
            if(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}!=f.text("evidence"))throw UserError("Decision evidence changed.")
            val parent=(f["parent"] as? JsonValue.Str)?.value
            if(parent!=null&&operation(scope,parent)==null)throw UserError("Parent source missing.")
            block(valid)
        }
    }
    fun syncPartitions():List<Pair<String,PartitionKey>> = synchronized(lock){helper.readableDatabase.rawQuery("SELECT id,origin,deployment,account,generation FROM partitions ORDER BY rowid",null).use{c->buildList{while(c.moveToNext())add(c.getString(0) to PartitionKey(ServerOrigin.parse(c.getString(1)),c.getString(2),c.getString(3),c.getString(4)))}}}
    // Product checkpoint and projection share B's native transaction; no parallel sync database.
    private fun syncRead(db:SQLiteDatabase,scope:String):String? {
        val prefix="phase-f/$scope/"
        val names=db.rawQuery("SELECT key FROM meta WHERE substr(key,1,?)=?",arrayOf(prefix.length.toString(),prefix)).use{c->buildSet{while(c.moveToNext())add(c.getString(0))}}
        val stored=meta(db,prefix+"count")?:if(names.isEmpty())return null else throw UserError("Incomplete retained synchronization checkpoint; recovery required.")
        val count=stored.toIntOrNull()?:throw UserError("Malformed retained synchronization checkpoint.")
        if(count !in 1..512)throw UserError("Invalid retained synchronization checkpoint.")
        val expected=setOf(prefix+"count",prefix+"sha256")+(0 until count).map{prefix+"chunk/"+it.toString().padStart(8,'0')}
        if(names!=expected)throw UserError("Conflicting retained synchronization chunks; recovery required.")
        val out=java.io.ByteArrayOutputStream()
        for(i in 0 until count){val encoded=meta(db,prefix+"chunk/"+i.toString().padStart(8,'0'))?:throw UserError("Incomplete retained synchronization checkpoint.");val decoded=java.util.Base64.getDecoder().decode(encoded);if(decoded.isEmpty()||decoded.size>65536||i<count-1&&decoded.size!=65536)throw UserError("Invalid retained checkpoint chunk; original retained.");out.write(decoded)}
        val raw=out.toByteArray();val digest=MessageDigest.getInstance("SHA-256").digest(raw).joinToString(""){"%02x".format(it)}
        if(digest!=meta(db,prefix+"sha256"))throw UserError("Retained synchronization checkpoint failed verification.")
        return Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(raw)).toString()
    }
    private fun syncWrite(db:SQLiteDatabase,scope:String,value:String){
        val raw=value.toByteArray(Charsets.UTF_8);if(raw.isEmpty()||raw.size>32*1024*1024)throw UserError("Checkpoint safety budget exceeded; original data retained.")
        val prefix="phase-f/$scope/";db.delete("meta","substr(key,1,?)=?",arrayOf(prefix.length.toString(),prefix))
        val count=(raw.size+65535)/65536
        for(i in 0 until count)putMeta(db,prefix+"chunk/"+i.toString().padStart(8,'0'),java.util.Base64.getEncoder().encodeToString(raw.copyOfRange(i*65536,minOf(raw.size,(i+1)*65536))))
        putMeta(db,prefix+"sha256",MessageDigest.getInstance("SHA-256").digest(raw).joinToString(""){"%02x".format(it)})
        putMeta(db,prefix+"count",count.toString())
    }
    fun syncState(scope:String):String?=synchronized(lock){syncRead(helper.readableDatabase,scope)}
    fun syncCheckpoint(scope:String,expected:String?,value:String)=transaction {db->
        if(syncRead(db,scope)!=expected)throw UserError("Synchronization state changed; review again.")
        syncWrite(db,scope,value)
    }
    fun syncProject(scope:String,expected:Pair<LocalRecord,List<LocalEntry>>?,state:String?,nextState:String,
                    rows:List<Row>,finalCommit:((()->Unit)->Unit))=transaction(finalCommit) {db->
        if(scope==UNOWNED||partitionKey(scope)==null)throw UserError("Choose an owned account first.")
        val current=find(db,scope,"library","favorites")?.let{it to entries(db,scope,"library","favorites")}
        if(current!=expected||syncRead(db,scope)!=state)throw UserError("Local favourites changed; review again.")
        val old=current?.second.orEmpty().groupBy{Row.storageSaved(it.payload).key}.mapValues{java.util.ArrayDeque(it.value)}
        val next=rows.map{row->val prior=old[row.key]?.pollFirst();LocalEntry(prior?.id?:uuid(),if(prior!=null&&Row.storageSaved(prior.payload)==row)prior.payload else row.storageJson())}
        // Remote materialization is not a new local edit and must not echo into B outbox.
        if(next!=current?.second.orEmpty())write(db,scope,"library","favorites","{}",next,enqueue=false)
        syncWrite(db,scope,nextState)
    }
    fun close()=synchronized(lock){helper.close();handles[file(context).absolutePath]?.remove(helper);Unit}
    init { try{synchronized(lock){migrate();handles.getOrPut(file(context).absolutePath){mutableSetOf()}.add(helper)}}catch(e:Exception){helper.close();throw e} }
    private fun meta(db:SQLiteDatabase,key:String):String?=db.rawQuery("SELECT value FROM meta WHERE key=?",arrayOf(key)).use {if(it.moveToFirst())it.getString(0)else null}
    private fun putMeta(db:SQLiteDatabase,key:String,value:String) {db.execSQL("INSERT OR REPLACE INTO meta VALUES(?,?)",arrayOf(key,value))}
    private fun recover(db:SQLiteDatabase,source:String,digest:String,reason:String){db.execSQL("INSERT OR IGNORE INTO recovery VALUES(?,?,?)",arrayOf(source,digest,reason))}
    private fun archive(db:SQLiteDatabase,source:String,bytes:ByteArray):Pair<String,Boolean> {
        val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val exists=db.rawQuery("SELECT 1 FROM sources WHERE source=? AND digest=?",arrayOf(source,digest)).use{it.moveToFirst()}
        if(!exists) {
            db.execSQL("INSERT INTO sources VALUES(?,?)",arrayOf(source,digest))
            for(start in bytes.indices step (64*1024))db.execSQL("INSERT INTO source_chunks VALUES(?,?,?,?)",arrayOf(source,digest,start/(64*1024),bytes.copyOfRange(start,minOf(bytes.size,start+64*1024))))
            val verification=MessageDigest.getInstance("SHA-256")
            db.rawQuery("SELECT bytes FROM source_chunks WHERE source=? AND digest=? ORDER BY position",arrayOf(source,digest)).use{c->while(c.moveToNext())verification.update(c.getBlob(0))}
            if(verification.digest().joinToString(""){"%02x".format(it)}!=digest)throw java.io.IOException("Local recovery snapshot verification failed")
        }
        checkpoint("source-archived")
        return digest to !exists
    }
    private fun sources():List<Pair<String,ByteArray>> {
        val prefs=context.getSharedPreferences("library",Context.MODE_PRIVATE)
        val decoded=prefs.all.filterValues {it is String}.map {(key,v)->"library/$key" to (v as String).toByteArray(Charsets.UTF_8)}
        val index=context.getSharedPreferences("saved_playlist_index",Context.MODE_PRIVATE).getString("rows",null)?.let{listOf("playlist-index/rows" to it.toByteArray(Charsets.UTF_8))}.orEmpty()
        val directory=File(context.filesDir,"saved-playlists")
        val listing=if(!directory.exists())emptyArray()else {
            if(!directory.isDirectory)throw java.io.IOException("Legacy playlist source is not a directory; data retained.")
            directory.listFiles()?:throw java.io.IOException("Could not list legacy playlists; data retained.")
        }
        val files=listing.filter{it.isFile}.sortedBy{it.name}.map {"playlist/${it.name}" to it.readBytes()}
        val xml=listOf("library","saved_playlist_index").mapNotNull {name->File(context.dataDir,"shared_prefs/$name.xml").takeIf{it.exists()}?.let{"original/$name.xml" to it.readBytes()}}
        return decoded+index+files+xml
    }
    private fun migrate() {
        val inputs=sources() // I/O failure stops initialization; never replace an unreadable source with empty data.
        transaction {db->
            val marker=meta(db,"migration")
            if(marker!=null&&marker!="1")throw UserError("Unsupported migration marker; local data retained for recovery.")
            val completed=marker!=null
            if(!completed && durableTables.any{table->db.rawQuery("SELECT 1 FROM $table LIMIT 1",null).use{it.moveToFirst()}})throw UserError("Incomplete local restore needs recovery; all retained durable state is preserved.")
            if(completed && meta(db,"installation")!=AndroidServerStorage(context).installationId())throw UserError("Installation identity mismatch; retain the database and review the restored copy.")
            if(!completed) {
                putMeta(db,"installation",AndroidServerStorage(context).installationId())
                val prefs=context.getSharedPreferences("library",Context.MODE_PRIVATE)
                putMeta(db,"mix_at",prefs.getLong("mix_legacy_at",System.currentTimeMillis()).toString())
                putMeta(db,"mix_recent",prefs.getString("mix_legacy_recent",prefs.getString("recent","[]"))?:"[]")
            }
            for((source,bytes) in inputs) {
                val (digest,fresh)=archive(db,source,bytes)
                if(completed) {if(fresh)recover(db,source,digest,"Restored or changed legacy source; original retained for explicit review, not imported again.");continue}
                if(source.startsWith("original/"))continue
                try {
                    val raw=ExactJson.encode(ExactJson.parse(bytes))
                    when {
                        source=="playlist-index/rows"-> {
                            val rows=(ExactJson.parse(bytes) as? JsonValue.Arr)?.items?:throw UserError("Unsupported playlist index")
                            rows.forEachIndexed {i,v->
                                val id=(v as? JsonValue.Obj)?.fields?.get("id") as? JsonValue.Str
                                val valid=id?.value?.let{runCatching{UUID.fromString(it)}.isSuccess}==true
                                if(!valid || !File(context.filesDir,"saved-playlists/${id!!.value}.json").isFile)recover(db,source,digest,"Playlist index occurrence $i has no readable primary snapshot; index retained, tracks not invented.")
                            }
                        }
                        source.startsWith("library/")-> {
                            val key=source.removePrefix("library/")
                            if(key in setOf("favorites","artists","albums","queue","recent")) {
                                val items=(ExactJson.parse(bytes) as? JsonValue.Arr)?.items?:throw UserError("Expected array")
                                val entries=items.mapIndexedNotNull {i,v->
                                    val payload=ExactJson.encode(v)
                                    try {
                                        Row.storageSaved(payload)
                                        if(payload.toByteArray(Charsets.UTF_8).size>VALUE_LIMIT) {
                                            recover(db,source,digest,"Oversized library occurrence at index $i; this value retained for recovery, supported siblings imported in order.")
                                            null
                                        }else LocalEntry(uuid(),payload)
                                    }catch(e:Exception){
                                        if(e !is UserError && e !is ProtocolFailure && e !is IllegalArgumentException && e !is ClassCastException && e !is NoSuchElementException)throw e
                                        recover(db,source,digest,"Unsupported record at index $i; raw source retained.");null
                                    }
                                }
                                write(db,UNOWNED,"library",key,"{}",entries)
                            } else if(key=="listening_history") {
                                val items=(ExactJson.parse(bytes) as? JsonValue.Arr)?.items?:throw UserError("Expected history array")
                                items.forEachIndexed {i,v->
                                    try {
                                        val o=(v as JsonValue.Obj).fields
                                        val row=Row.storageSaved(ExactJson.encode(o.getValue("track")))
                                        val at=o.number("at");val heard=o.number("heardMs")
                                        if(at<=0||!HistoryQualification.valid(heard,null,"legacy_qualified"))throw UserError("Uncertain qualification")
                                        val id=uuid()
                                        val payload=jsonEncode(jsonObject(historyPayload(id,row,at,heard,null,"legacy_qualified",meta(db,"installation")!!,"legacy-review"))+
                                            mapOf("legacy_payload" to v,"track" to o.getValue("track")))
                                        write(db,UNOWNED,"history",id,payload)
                                    }catch(e:Exception){
                                        if(e !is UserError && e !is ProtocolFailure && e !is IllegalArgumentException && e !is ClassCastException && e !is NoSuchElementException)throw e
                                        recover(db,source,digest,"Uncertain history occurrence $i; not promoted to qualified history.")
                                    }
                                }
                            } else if(key!="mix_legacy_recent") recover(db,source,digest,"Unsupported legacy preference retained.")
                        }
                        source.startsWith("playlist/") && source.endsWith(".json")-> {
                            val o=jsonObject(raw);val id=o.text("id");UUID.fromString(id);o.text("title");o.number("createdAt")
                            if(source!="playlist/$id.json")throw UserError("Mismatched playlist identity")
                            val tracks=(o["tracks"] as? JsonValue.Arr)?.items?:throw UserError("Missing tracks")
                            val retainedIds=when(val v=o["occurrenceIds"]){null->null;is JsonValue.Arr->v.items.map{(it as? JsonValue.Str)?.value?:throw UserError("Invalid retained occurrence ID")};else->throw UserError("Invalid retained occurrences")}
                            if(retainedIds!=null&&(retainedIds.size!=tracks.size||retainedIds.toSet().size!=retainedIds.size))throw UserError("Ambiguous retained occurrences")
                            retainedIds?.forEach(::requireUuid)
                            val entries=tracks.mapIndexed {i,v->val payload=ExactJson.encode(v);Row.storageSaved(payload);LocalEntry(retainedIds?.get(i)?:uuid(),payload)}
                            if(find(db,UNOWNED,"playlist",id)!=null)throw UserError("Duplicate playlist")
                            write(db,UNOWNED,"playlist",id,jsonEncode(o-"tracks"-"occurrenceIds"),entries)
                        }
                        else->recover(db,source,digest,"Unsupported legacy file retained.")
                    }
                    checkpoint("document-imported")
                }catch(e:MigrationInterruption){throw e}
                catch(e:Exception){
                    if(e !is UserError && e !is ProtocolFailure && e !is IllegalArgumentException && e !is ClassCastException && e !is NoSuchElementException)throw e
                    val reason=if(source.startsWith("playlist/"))"Blocked playlist ${source.removePrefix("playlist/")}: corrupt or unsupported occurrence/value; entire snapshot retained, no shortened playlist imported."
                        else "Corrupt or unsupported source; exact bytes retained, no automatic import."
                    recover(db,source,digest,reason)
                }
            }
            if(!completed){checkpoint("before-marker");putMeta(db,"migration","1")}
        }
        checkpoint("after-commit")
    }
    fun installationId():String=synchronized(lock){meta(helper.readableDatabase,"installation")!!}
    fun mixRecent(now:Long):List<Row> = synchronized(lock) {
        val db=helper.readableDatabase
        if(now-(meta(db,"mix_at")?.toLongOrNull()?:0) !in 0..30*86400000L)emptyList()
        else try {(ExactJson.parse(meta(db,"mix_recent")?:"[]") as JsonValue.Arr).items.map{Row.storageSaved(ExactJson.encode(it))}}catch(_:Exception){emptyList()}
    }
    private fun record(cursor:android.database.Cursor)=LocalRecord(cursor.getString(0),cursor.getString(1),cursor.getString(2),cursor.getLong(3),cursor.getString(4),cursor.getInt(5)!=0)
    private fun find(db:SQLiteDatabase,scope:String,collection:String,id:String):LocalRecord?=db.rawQuery("SELECT scope,collection,id,revision,payload,deleted FROM records WHERE scope=? AND collection=? AND id=?",arrayOf(scope,collection,id)).use {if(it.moveToFirst())record(it)else null}
    fun get(scope:String,collection:String,id:String):LocalRecord?=synchronized(lock){find(helper.readableDatabase,scope,collection,id)?.takeUnless{it.deleted}}
    /** Ownership/revision checks need current tombstones too; ordinary UI get remains active-only. */
    fun currentSnapshot(scope:String,collection:String,id:String):Pair<LocalRecord,List<LocalEntry>>?=transaction {db->
        find(db,scope,collection,id)?.let{it to entries(db,scope,collection,id)}
    }
    fun snapshot(scope:String,collection:String,id:String):Pair<LocalRecord,List<LocalEntry>>?=transaction {db->find(db,scope,collection,id)?.takeUnless{it.deleted}?.let{it to entries(db,scope,collection,id)}}
    fun records(scope:String,collection:String):List<LocalRecord> = synchronized(lock){helper.readableDatabase.rawQuery("SELECT scope,collection,id,revision,payload,deleted FROM records WHERE scope=? AND collection=? AND deleted=0 ORDER BY rowid DESC",arrayOf(scope,collection)).use {c->buildList {while(c.moveToNext())add(record(c))}}}
    fun playlistRows(scope:String):List<Row> = transaction {db->
        db.rawQuery("SELECT r.id,r.payload,(SELECT COUNT(*) FROM entries e WHERE e.scope=r.scope AND e.collection=r.collection AND e.document=r.id),(SELECT payload FROM entries e WHERE e.scope=r.scope AND e.collection=r.collection AND e.document=r.id ORDER BY position LIMIT 1) FROM records r WHERE r.scope=? AND r.collection='playlist' AND r.deleted=0 ORDER BY r.rowid DESC",arrayOf(scope)).use {c->buildList {
            while(c.moveToNext())add(Row("saved",c.getString(0),jsonObject(c.getString(1)).text("title"),"${c.getLong(2)} songs",artwork=if(c.isNull(3))""else Row.storageSaved(c.getString(3)).artwork))
        }}
    }
    private fun entries(db:SQLiteDatabase,scope:String,collection:String,id:String):List<LocalEntry> = db.rawQuery("SELECT id,payload FROM entries WHERE scope=? AND collection=? AND document=? ORDER BY position",arrayOf(scope,collection,id)).use {c->buildList{while(c.moveToNext())add(LocalEntry(c.getString(0),c.getString(1)))}}
    fun entries(scope:String,collection:String,id:String):List<LocalEntry> = synchronized(lock){entries(helper.readableDatabase,scope,collection,id)}
    private fun write(db:SQLiteDatabase,scope:String,collection:String,id:String,payload:String,items:List<LocalEntry>?=null,deleted:Boolean=false,enqueue:Boolean=true):LocalRecord {
        // Per-value safety for Android's CursorWindow, not a collection/playlist count cap.
        if(payload.toByteArray(Charsets.UTF_8).size>VALUE_LIMIT || items?.any{it.payload.toByteArray(Charsets.UTF_8).size>VALUE_LIMIT}==true)throw UserError("Unsupported oversized metadata value; original migration source retained for review.")
        if(scope!=UNOWNED && !db.rawQuery("SELECT 1 FROM partitions WHERE id=?",arrayOf(scope)).use{it.moveToFirst()})throw UserError("Unknown local account partition.")
        val revision=Math.addExact(find(db,scope,collection,id)?.revision?:0,1)
        db.execSQL("INSERT OR REPLACE INTO records VALUES(?,?,?,?,?,?)",arrayOf<Any>(scope,collection,id,revision,payload,if(deleted)1 else 0))
        if(items!=null) {
            if(items.map{it.id}.toSet().size!=items.size)throw UserError("Duplicate occurrence ID.")
            db.execSQL("DELETE FROM entries WHERE scope=? AND collection=? AND document=?",arrayOf(scope,collection,id))
            val statement=db.compileStatement("INSERT INTO entries VALUES(?,?,?,?,?,?)")
            statement.use {s->items.forEachIndexed {i,e->requireUuid(e.id);s.clearBindings();s.bindString(1,scope);s.bindString(2,collection);s.bindString(3,id);s.bindString(4,e.id);s.bindLong(5,i.toLong());s.bindString(6,e.payload);s.executeInsert()}}
        }
        checkpoint("edit-written")
        if(enqueue && scope!=UNOWNED && !(collection=="library"&&id in setOf("queue","recent"))) {
            val op=uuid()
            db.execSQL("INSERT INTO outbox(id,scope,collection,document,revision,payload,deleted) VALUES(?,?,?,?,?,?,?)",arrayOf<Any>(op,scope,collection,id,revision,payload,if(deleted)1 else 0))
            db.execSQL("INSERT INTO outbox_entries SELECT ?,id,position,payload FROM entries WHERE scope=? AND collection=? AND document=?",arrayOf(op,scope,collection,id))
        }
        checkpoint("outbox-written")
        return LocalRecord(scope,collection,id,revision,payload,deleted)
    }
    fun replace(scope:String,collection:String,id:String,payload:String,items:List<LocalEntry>?=null,expected:Long?=null,deleted:Boolean=false):LocalRecord=transaction {db->
        if(collection=="history")throw UserError("Listening events are immutable; use the qualified event writer.")
        if(expected!=null && (find(db,scope,collection,id)?.revision?:0)!=expected)throw UserError("Local record changed; reload before editing.")
        write(db,scope,collection,id,payload,items,deleted)
    }
    fun library(scope:String,key:String):List<Row> = entries(scope,"library",key).map {Row.storageSaved(it.payload)}
    fun saveLibrary(scope:String,key:String,rows:List<Row>)=transaction {db->saveRows(db,scope,key,rows)}
    private fun saveRows(db:SQLiteDatabase,scope:String,key:String,rows:List<Row>) {
        val old=entries(db,scope,"library",key).groupBy{Row.storageSaved(it.payload).key}.mapValues{java.util.ArrayDeque(it.value)}
        val next=rows.map {row-> val prior=old[row.key]?.pollFirst();LocalEntry(prior?.id?:uuid(),if(prior!=null&&Row.storageSaved(prior.payload)==row)prior.payload else row.storageJson())}
        write(db,scope,"library",key,"{}",next)
    }
    fun toggle(scope:String,key:String,row:Row):Boolean=transaction {db->
        val old=entries(db,scope,"library",key).map{Row.storageSaved(it.payload)};val add=old.none{it.key==row.key}
        saveRows(db,scope,key,if(add)listOf(row)+old else old.filter{it.key!=row.key});add
    }
    fun recent(scope:String,row:Row)=transaction {db->val old=entries(db,scope,"library","recent").map{Row.storageSaved(it.payload)};saveRows(db,scope,"recent",listOf(row)+old.filter{it.key!=row.key})}
    fun partition(key:PartitionKey):String=transaction {db->
        val canonical=ServerOrigin.parse(key.origin.value).value
        if(key.account.isEmpty())throw UserError("Missing account identity")
        for(id in listOf(key.deployment,key.generation))requireUuid(id)
        val args=arrayOf(canonical,key.deployment,key.account,key.generation)
        db.rawQuery("SELECT id FROM partitions WHERE origin=? AND deployment=? AND account=? AND generation=?",args).use{if(it.moveToFirst())return@transaction it.getString(0)}
        uuid().also{db.execSQL("INSERT INTO partitions VALUES(?,?,?,?,?)",arrayOf(it,*args))}
    }
    fun partitionKey(scope:String):PartitionKey? = synchronized(lock){
        helper.readableDatabase.rawQuery("SELECT origin,deployment,account,generation FROM partitions WHERE id=?",arrayOf(scope)).use{c->
            if(!c.moveToFirst())null else PartitionKey(ServerOrigin.parse(c.getString(0)),c.getString(1),c.getString(2),c.getString(3))
        }
    }
    fun adopt(collection:String,id:String,partition:String,confirmed:Boolean,expectedRevision:Long):LocalRecord=transaction {db->
        if(!confirmed||partition==UNOWNED)throw UserError("Explicit ownership review is required.")
        val old=find(db,UNOWNED,collection,id)?.takeUnless{it.deleted}?:throw UserError("Unowned record not found")
        if(old.revision!=expectedRevision)throw UserError("Unowned data changed; review again before assigning ownership.")
        if(collection=="library"&&id in setOf("queue","recent"))throw UserError("Playback and recents remain local.")
        if(collection=="history") {
            if(jsonObject(old.payload).text("provenance")!="measured")throw UserError("Historical/restored event requires identity review; preserved locally.")
            // Adoption is a history creation route too. Resolve both scopes before any write;
            // contradictory source evidence freezes, and even exact target reservations need review.
            checkReservation(historyReservation(db,UNOWNED,id),old.payload)
            if(historyReservation(db,partition,id)!=null)throw UserError("Target listening identity is reserved; explicit conflict review required.")
        }
        if(find(db,partition,collection,id)!=null)throw UserError("Target already exists; explicit conflict review required")
        // Copy-on-review keeps the original unowned data recoverable. Never silently move or rebase.
        write(db,partition,collection,id,old.payload,entries(db,UNOWNED,collection,id))
    }
    /** B writer lease: shared handle mutex plus SQLite writer exclusion across processes.
     * Reads are detached before entering C; no callback reacquires B or credential storage.
     * The transaction stays open until C's native commit/rollback has finished.
     */
    internal fun <T> withReviewedSource(scope:String,operation:String,maximumBytes:Long=Long.MAX_VALUE,
        block:(PendingEdit?,List<LocalEntry>,Pair<LocalRecord,List<LocalEntry>>?)->T):T=transaction {db->
        val op=pendingEdit(db,scope,operation)
        val size=db.rawQuery("SELECT COALESCE(SUM(length(CAST(e.payload AS BLOB))+length(e.id)),0) FROM outbox_entries e JOIN outbox o ON o.id=e.operation WHERE o.scope=? AND o.id=?",arrayOf(scope,operation)).use{it.moveToFirst();it.getLong(0)}
        if(size>maximumBytes)throw FavouriteReviewBudget()
        val occurrences=outboxEntries(scope,operation)
        val current=op?.record?.let{r->find(db,scope,r.collection,r.id)?.let{it to entries(db,scope,r.collection,r.id)}}
        val path=file(context).absolutePath
        evidenceLeases.get().add(path)
        try{block(op,occurrences,current)}finally{evidenceLeases.get().remove(path)}
    }
    private fun partitionJson(p:PartitionKey)=ExactJson.obj("origin" to jsonText(p.origin.value),"deployment" to jsonText(p.deployment),"account" to jsonText(p.account),"generation" to jsonText(p.generation))
    /** Durable ownership reservation BEFORE entering the other database. A crash leaves a resumable reservation. */
    internal fun reserveHistorySource(scope:String,id:String,revision:Long,p:PartitionKey,event:ListeningEvent,confirmed:Boolean):LocalRecord=transaction {db->
        if(!confirmed)throw UserError("Explicit history identity and ownership review required.")
        if(scope!=UNOWNED&&partitionKey(scope)!=p)throw UserError("History belongs to another partition.")
        val record=find(db,scope,"history",id)?.takeUnless{it.deleted}?:throw UserError("Retained qualified history not found.")
        if(record.revision!=revision||event.id!=id)throw UserError("History changed; review again.")
        val f=jsonObject(record.payload);val row=Row.storageSaved(ExactJson.encode(f.getValue("track")))
        val duration=if(f.getValue("duration_ms")===JsonValue.Null)null else f.number("duration_ms")
        val provenance=f.text("provenance")
        if(row.kind!="track"||event.track!=MediaRef("tido","track",row.id)||event.installation!=f.text("installation_id")||
            event.at!=f.number("at_ms")||event.heard!=f.number("heard_ms")||event.duration!=duration||event.version!=2L||event.provenance!=provenance||
            provenance=="legacy_qualified"&&(f.text("local_origin")!="legacy-review"||"legacy_payload" !in f))throw UserError("Retained history evidence differs; original preserved.")
        checkHistorySourceReservations(db,scope,record,p)
        val name="phase-d/history-owner/$id"
        val reservation=ExactJson.obj("partition" to partitionJson(p),"event" to event.json())
        val old=meta(db,name)
        if(old!=null&&!StructuralJson.equal(ExactJson.parse(old),reservation))throw UserError("History identity already reserved; explicit recovery required.")
        if(old==null)putMeta(db,name,ExactJson.encode(reservation))
        record
    }
    internal fun <T> withHistorySource(scope:String,record:LocalRecord,p:PartitionKey,event:ListeningEvent,block:(Boolean)->T):T=transaction {db->
        checkHistorySourceReservations(db,scope,record,p)
        val expected=ExactJson.obj("partition" to partitionJson(p),"event" to event.json())
        val raw=meta(db,"phase-d/history-owner/${record.id}")
        val valid=raw!=null&&StructuralJson.equal(ExactJson.parse(raw),expected)&&find(db,scope,"history",record.id)==record
        val path=file(context).absolutePath;evidenceLeases.get().add(path)
        try{block(valid)}finally{evidenceLeases.get().remove(path)}
    }
    private fun checkHistorySourceReservations(db:SQLiteDatabase,scope:String,record:LocalRecord,p:PartitionKey) {
        if(scope!=UNOWNED&&partitionKey(scope)!=p)throw UserError("History belongs to another partition.")
        checkReservation(historyReservation(db,scope,record.id),record.payload)
        if(scope==UNOWNED) {
            val target=db.rawQuery("SELECT id FROM partitions WHERE origin=? AND deployment=? AND account=? AND generation=?",arrayOf(p.origin.value,p.deployment,p.account,p.generation)).use{if(it.moveToFirst())it.getString(0)else null}
            if(target!=null&&historyReservation(db,target,record.id)!=null)throw UserError("Destination listening identity is reserved; explicit conflict review required.")
        }
    }
    private fun portableDraftSnapshot(db:SQLiteDatabase,scope:String):JsonValue {
        var budget=0L
        fun charge(raw:String) {budget+=raw.toByteArray(Charsets.UTF_8).size+64L;if(budget>20*1024*1024)throw UserError("Retained drafts exceed safe review limits; no export delivered.")}
        fun bounded(raw:String):JsonValue {charge(raw);return ExactJson.parse(raw)}
        val values=mutableListOf<JsonValue>()
        db.rawQuery("SELECT id,payload FROM outbox WHERE scope=? AND collection IN ('library','playlist','history') AND NOT(collection='library' AND document IN ('queue','recent')) ORDER BY sequence",arrayOf(scope)).use{rows->while(rows.moveToNext()) {
            val operation=rows.getString(0);charge(operation);val payload=bounded(rows.getString(1));val occurrences=mutableListOf<JsonValue>()
            db.rawQuery("SELECT id,payload FROM outbox_entries WHERE operation=? ORDER BY position",arrayOf(operation)).use{entries->while(entries.moveToNext()) {
                val id=entries.getString(0);charge(id);occurrences+=ExactJson.obj("id" to jsonText(id),"payload" to bounded(entries.getString(1)))
            }}
            values+=ExactJson.obj("operation" to jsonText(operation),"payload" to payload,"entries" to JsonValue.Arr(occurrences))
        }}
        return JsonValue.Arr(values)
    }
    internal fun <T> withPortableDrafts(scope:String,p:PartitionKey,block:(JsonValue)->T):T=transaction {db->
        if(scope==UNOWNED||partitionKey(scope)!=p)throw UserError("Portable drafts require the exact owned partition.")
        val drafts=portableDraftSnapshot(db,scope);val path=file(context).absolutePath;evidenceLeases.get().add(path)
        try{block(drafts)}finally{evidenceLeases.get().remove(path)}
    }
    /** One B writer snapshot across old/fresh partitions and unowned reserved sources. */
    internal fun <T> withGenerationSources(oldScope:String,freshScope:String,old:PartitionKey,fresh:PartitionKey,block:(JsonValue)->T):T=transaction {db->
        if(partitionKey(oldScope)!=old||partitionKey(freshScope)!=fresh)throw UserError("Generation evidence requires exact owned partitions.")
        var size=0L
        fun parse(raw:String):JsonValue {size+=raw.toByteArray(Charsets.UTF_8).size;if(size>20*1024*1024)throw UserError("Recovery evidence exceeds safe review limits.");return ExactJson.parse(raw)}
        val oldValues=mutableListOf<JsonValue>();val freshValues=mutableListOf<JsonValue>()
        db.rawQuery("SELECT key,value FROM meta WHERE substr(key,1,22)='phase-d/history-owner/'",null).use{c->while(c.moveToNext()) {
            val value=parse(c.getString(1));val partition=(value as? JsonValue.Obj)?.fields?.get("partition")?:throw UserError("History ownership needs recovery.")
            val target=when {StructuralJson.equal(partition,partitionJson(old))->oldValues;StructuralJson.equal(partition,partitionJson(fresh))->freshValues;else->null}
            if(target!=null) {
                val id=c.getString(0).removePrefix("phase-d/history-owner/");requireUuid(id)
                val records=listOf(oldScope,freshScope,UNOWNED).mapNotNull{scope->find(db,scope,"history",id)?.let{r->
                    checkReservation(historyReservation(db,scope,id),r.payload)
                    ExactJson.obj("scope" to jsonText(scope),"payload" to parse(r.payload))
                }}
                target+=ExactJson.obj("reservation" to value,"sources" to JsonValue.Arr(records))
            }
        }}
        for((scope,values) in listOf(oldScope to oldValues,freshScope to freshValues)) {
            val drafts=portableDraftSnapshot(db,scope)
            if((drafts as JsonValue.Arr).items.isNotEmpty())values+=ExactJson.obj("portable_drafts" to drafts)
            val checkpoint=syncRead(db,scope)
            val children=db.rawQuery("SELECT id FROM outbox WHERE scope=? AND collection='reconciliation' ORDER BY sequence",arrayOf(scope)).use{c->buildList{while(c.moveToNext())add(c.getString(0))}}
            val prefix="favourite-decision/$scope/"
            val indexes=db.rawQuery("SELECT key,value FROM meta WHERE substr(key,1,?)=?",arrayOf(prefix.length.toString(),prefix)).use{c->buildMap{while(c.moveToNext())put(c.getString(0),c.getString(1))}}
            if(checkpoint!=null||children.isNotEmpty()||indexes.isNotEmpty()) {
                val owner=if(scope==oldScope)old else fresh
                val state=checkpoint?.let{parse(it)}?:throw UserError("Missing product checkpoint; evidence retained.")
                val sf=(state as? JsonValue.Obj)?.fields?:throw UserError("Malformed product checkpoint.")
                if(sf["consent"] !is JsonValue.Bool)throw UserError("Product consent needs recovery.")
                val baseline=(sf["baseline"] as? JsonValue.Arr)?.items.orEmpty()
                if(sf["baseline"]!=null&&sf["baseline"] !is JsonValue.Arr)throw UserError("Malformed product baseline.")
                val keys=baseline.map{RemoteRecord.parse(Resource.FAVOURITES,it).key};if(keys.distinct().size!=keys.size)throw UserError("Ambiguous product baseline.")
                fun operation(id:String):JsonValue {
                    val op=pendingEdit(db,scope,id)?:throw UserError("Missing owned product parent/source.")
                    return ExactJson.obj("operation" to jsonText(id),"collection" to jsonText(op.record.collection),"document" to jsonText(op.record.id),"revision" to JsonValue.Num(op.record.revision.toString()),"payload" to parse(op.record.payload),
                        "entries" to JsonValue.Arr(outboxEntries(scope,id).map{ExactJson.obj("id" to jsonText(it.id),"payload" to parse(it.payload))}))
                }
                val decisions=children.map{id->
                    requireUuid(id);val child=pendingEdit(db,scope,id)!!;if(child.record.id!="favorites")throw UserError("Invalid product document.");val header=jsonObject(child.record.payload)
                    if(header.keys!=setOf("parent","review","key","choice","evidence")||header.text("choice") !in setOf("use-server","keep-local"))throw UserError("Unsupported product decision.")
                    requireUuid(header.text("review"));val name=prefix+header.text("review")+"/"+header.text("choice")+"/"+header.text("key")
                    if(indexes[name]!=id||indexes.values.count{it==id}!=1)throw UserError("Ambiguous product decision index.")
                    val source="favourite-decision/$scope/$id";val digest=header.text("evidence")
                    val hashes=db.rawQuery("SELECT digest FROM sources WHERE source=?",arrayOf(source)).use{c->buildList{while(c.moveToNext())add(c.getString(0))}}
                    if(hashes!=listOf(digest))throw UserError("Missing or ambiguous product archive.")
                    val bytes=sourceBytes(db,source,digest)
                    if(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}!=digest)throw UserError("Corrupt product archive; original retained.")
                    val raw=Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                    val archive=parse(raw);val af=(archive as JsonValue.Obj).fields
                    if(af["archive_version"]!=JsonValue.Num("2"))throw UserError("Legacy product archive retained frozen; occurrence proof requires explicit audit.")
                    if(af["decision_key"]!=header["key"]||af["decision_choice"]!=header["choice"])throw UserError("Product decision differs from immutable archive.")
                    if(!StructuralJson.equal(af["partition"],partitionJson(owner))||af["review"]!=header["review"])throw UserError("Product archive belongs to another review/account/generation.")
                    fun rawEntries(items:List<LocalEntry>)=JsonValue.Arr(items.map{ExactJson.obj("id" to jsonText(it.id),"payload" to jsonText(it.payload))})
                    val childEntries=outboxEntries(scope,id)
                    if(!StructuralJson.equal(af["source_entries"],rawEntries(childEntries)))throw UserError("Legacy or corrupt product occurrence proof; retain frozen for explicit audit.")
                    val parent=header["parent"]
                    val parentProof=if(parent is JsonValue.Str){val op=pendingEdit(db,scope,parent.value)?:throw UserError("Missing product parent.");ExactJson.obj("operation" to parent,"revision" to JsonValue.Num(op.record.revision.toString()),"payload" to jsonText(op.record.payload),"deleted" to JsonValue.Bool(op.record.deleted),"entries" to rawEntries(outboxEntries(scope,op.id)))}else JsonValue.Null
                    if(!StructuralJson.equal(af["parent_source"],parentProof))throw UserError("Missing or corrupt product parent proof.")
                    if(parent!==JsonValue.Null&&parent !is JsonValue.Str)throw UserError("Invalid product parent.")
                    if(parent is JsonValue.Str){val op=pendingEdit(db,scope,parent.value)?:throw UserError("Missing product parent.");if(op.record.collection!="library"||op.record.id!="favorites")throw UserError("Invalid product parent kind.")}
                    val record=af["local_record"]
                    if(record is JsonValue.Obj&&ExactJson.int64(record.fields.getValue("revision"))!=child.record.revision)throw UserError("Product revision differs from archive.")
                    ExactJson.obj("child" to operation(id),"parent" to (if(parent is JsonValue.Str)operation(parent.value)else JsonValue.Null),"archive" to archive)
                }
                if(indexes.values.toSet()!=children.toSet())throw UserError("Orphaned product decision index.")
                val current=find(db,scope,"library","favorites")
                val currentJson=current?.let{ExactJson.obj("revision" to JsonValue.Num(it.revision.toString()),"payload" to parse(it.payload),"deleted" to JsonValue.Bool(it.deleted),"entries" to JsonValue.Arr(entries(db,scope,"library","favorites").map{e->ExactJson.obj("id" to jsonText(e.id),"payload" to parse(e.payload))}))}?:JsonValue.Null
                values+=ExactJson.obj("phase_f" to ExactJson.obj("checkpoint" to state,"current" to currentJson,"decisions" to JsonValue.Arr(decisions)))
            }
        }
        val value=ExactJson.obj("old" to JsonValue.Arr(oldValues),"fresh" to JsonValue.Arr(freshValues))
        val path=file(context).absolutePath;evidenceLeases.get().add(path)
        try{block(value)}finally{evidenceLeases.get().remove(path)}
    }
    fun outbox(scope:String):List<PendingEdit> = synchronized(lock){helper.readableDatabase.rawQuery("SELECT id,scope,collection,document,revision,payload,deleted FROM outbox WHERE scope=? ORDER BY sequence",arrayOf(scope)).use {c->buildList{while(c.moveToNext())add(PendingEdit(c.getString(0),LocalRecord(c.getString(1),c.getString(2),c.getString(3),c.getLong(4),c.getString(5),c.getInt(6)!=0)))}}}
    fun outboxEntries(scope:String,operation:String):List<LocalEntry> = synchronized(lock){helper.readableDatabase.rawQuery("SELECT e.id,e.payload FROM outbox_entries e JOIN outbox o ON o.id=e.operation WHERE o.scope=? AND o.id=? ORDER BY e.position",arrayOf(scope,operation)).use{c->buildList{while(c.moveToNext())add(LocalEntry(c.getString(0),c.getString(1)))}}}
    fun recovery():List<RecoveryItem> = synchronized(lock){helper.readableDatabase.rawQuery("SELECT source,digest,reason FROM recovery ORDER BY source",null).use{c->buildList{while(c.moveToNext())add(RecoveryItem(c.getString(0),c.getString(1),c.getString(2)))}}}
    private fun sourceBytes(db:SQLiteDatabase,source:String,digest:String):ByteArray {val out=java.io.ByteArrayOutputStream();db.rawQuery("SELECT bytes FROM source_chunks WHERE source=? AND digest=? ORDER BY position",arrayOf(source,digest)).use{c->while(c.moveToNext())out.write(c.getBlob(0))};return out.toByteArray()}
    fun sourceBytes(source:String,digest:String):ByteArray=synchronized(lock){sourceBytes(helper.readableDatabase,source,digest)}
    private fun pendingJson(e:QualifiedListen)=jsonEncode(mapOf("id" to jsonText(e.id),"track" to ExactJson.parse(e.row.storageJson()),"at" to JsonValue.Num(e.at.toString()),"heard" to JsonValue.Num(e.heardMs.toString()),"duration" to (e.durationMs?.let{JsonValue.Num(it.toString())}?:JsonValue.Null),"context" to jsonText(e.context)))
    private fun parsePending(raw:String):QualifiedListen {val o=jsonObject(raw);return QualifiedListen(o.text("id"),Row.storageSaved(ExactJson.encode(o.getValue("track"))),o.number("at"),o.number("heard"),if(o["duration"]===JsonValue.Null)null else o.number("duration"),o.text("context"))}
    private fun cursorKey(scope:String,context:String)="listen-cursor/$scope/$context"
    private fun cursorJson(c:ListeningCheckpoint)=jsonEncode(mapOf("id" to jsonText(c.id),"track" to ExactJson.parse(c.row.storageJson()),"heard" to JsonValue.Num(c.heardMs.toString()),"duration" to (c.durationMs?.let{JsonValue.Num(it.toString())}?:JsonValue.Null)))
    private data class HistoryReservation(val payload:String,val terminal:Boolean)
    private fun measuredPayload(db:SQLiteDatabase,e:QualifiedListen)=historyPayload(e.id,e.row,e.at,e.heardMs,e.durationMs,"measured",meta(db,"installation")!!,"measured")
    /** Existing v1 surfaces are the durable reservation. Resolve all of them inside the write transaction.
     * An inconsistent restored/pre-correction combination freezes; it is never automatically repaired.
     */
    private fun historyReservation(db:SQLiteDatabase,scope:String,id:String):HistoryReservation? {
        val candidates=mutableListOf<HistoryReservation>()
        find(db,scope,"history",id)?.let{candidates+=HistoryReservation(it.payload,true)}
        meta(db,"listen-pending/$scope/$id")?.let{raw->
            val event=parsePending(raw)
            if(event.id!=id)throw UserError("Frozen listening identity needs recovery.")
            candidates+=HistoryReservation(measuredPayload(db,event),false)
        }
        db.rawQuery("SELECT payload FROM outbox WHERE scope=? AND collection='history' AND document=?",arrayOf(scope,id)).use{c->while(c.moveToNext())candidates+=HistoryReservation(c.getString(0),true)}
        val source="unqualified-event/$scope/$id"
        db.rawQuery("SELECT digest FROM sources WHERE source=?",arrayOf(source)).use{c->while(c.moveToNext())candidates+=HistoryReservation(sourceBytes(db,source,c.getString(0)).toString(Charsets.UTF_8),true)}
        if(candidates.map{it.payload}.distinct().size>1)throw UserError("Conflicting retained listening identity; evidence preserved for review.")
        return candidates.firstOrNull()?.let{HistoryReservation(it.payload,candidates.any{v->v.terminal})}
    }
    private fun checkReservation(reservation:HistoryReservation?,payload:String) {
        if(reservation!=null&&reservation.payload!=payload)throw UserError("Immutable listening event conflict; original evidence retained.")
    }
    fun saveListening(scope:String,c:ListeningCheckpoint)=transaction {db->
        requireUuid(c.id)
        // Preflight every event before changing cursor/journal state.
        val proposed=mutableMapOf<String,String>()
        val checked=c.pending.map{event->
            requireUuid(event.id)
            val payload=measuredPayload(db,event)
            val previous=proposed.putIfAbsent(event.id,payload)
            if(previous!=null&&previous!=payload)throw UserError("Conflicting pending listening identities; original evidence retained.")
            val reserved=historyReservation(db,scope,event.id)
            checkReservation(reserved,payload)
            event to reserved
        }
        for((event,reserved) in checked) {
            val key="listen-pending/$scope/${event.id}";val payload=pendingJson(event)
            if(reserved?.terminal==true)db.execSQL("DELETE FROM meta WHERE key=?",arrayOf(key))
            else if(meta(db,key)==null)putMeta(db,key,payload) // Keep the original frozen context as well as payload.
        }
        putMeta(db,cursorKey(scope,c.context),cursorJson(c))
    }
    fun pendingListening(scope:String):List<QualifiedListen> = synchronized(lock){helper.readableDatabase.rawQuery("SELECT value FROM meta WHERE substr(key,1,?)=? ORDER BY rowid",arrayOf("listen-pending/$scope/".length.toString(),"listen-pending/$scope/")).use{c->buildList{while(c.moveToNext())add(parsePending(c.getString(0)))}}}
    fun listening(scope:String,context:String):ListeningCheckpoint?=synchronized(lock){
        val db=helper.readableDatabase;val raw=meta(db,cursorKey(scope,context))?:return@synchronized null;val o=jsonObject(raw);val id=o.text("id")
        val qualified=find(db,scope,"history",id)!=null||db.rawQuery("SELECT 1 FROM recovery WHERE source=? LIMIT 1",arrayOf("unqualified-event/$scope/$id")).use{it.moveToFirst()}
        ListeningCheckpoint(id,Row.storageSaved(ExactJson.encode(o.getValue("track"))),o.number("heard"),if(o["duration"]===JsonValue.Null)null else o.number("duration"),context,qualified)
    }
    fun recordHistory(scope:String,id:String,row:Row,at:Long,heard:Long,duration:Long?,provenance:String="measured",queueContext:String="")=transaction {db->
        requireUuid(id)
        val payload=historyPayload(id,row,at,heard,duration,provenance,meta(db,"installation")!!,"measured")
        val reserved=historyReservation(db,scope,id)
        checkReservation(reserved,payload)
        if(reserved?.terminal==true){db.execSQL("DELETE FROM meta WHERE key=?",arrayOf("listen-pending/$scope/$id"));return@transaction}
        if(queueContext.isNotEmpty()&&meta(db,cursorKey(scope,queueContext))==null)putMeta(db,cursorKey(scope,queueContext),cursorJson(ListeningCheckpoint(id,row,heard,duration,queueContext)))
        if(at<=0||provenance!="measured"||!HistoryQualification.valid(heard,duration,provenance)) {
            val source="unqualified-event/$scope/$id";val (digest,_)=archive(db,source,payload.toByteArray(Charsets.UTF_8))
            recover(db,source,digest,"Uncertain listening event retained; not scored or added to account outbox.")
            db.execSQL("DELETE FROM meta WHERE key=?",arrayOf("listen-pending/$scope/$id"))
            return@transaction
        }
        write(db,scope,"history",id,payload)
        db.execSQL("DELETE FROM meta WHERE key=?",arrayOf("listen-pending/$scope/$id"))
    }
    private fun historyPayload(id:String,row:Row,at:Long,heard:Long,duration:Long?,provenance:String,installation:String,origin:String)=jsonEncode(linkedMapOf(
        "event_id" to jsonText(id),"installation_id" to jsonText(installation),"track" to ExactJson.parse(row.storageJson()),
        "at_ms" to JsonValue.Num(at.toString()),"heard_ms" to JsonValue.Num(heard.toString()),"duration_ms" to (duration?.let{JsonValue.Num(it.toString())}?:JsonValue.Null),
        "qualification_version" to JsonValue.Num("2"),"provenance" to jsonText(provenance),"local_origin" to jsonText(origin)))
}
class MigrationInterruption : RuntimeException("Synthetic migration interruption")
