package org.groovedl.server

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Keys are internal names. Payloads are exact UTF-8 JSON, never credential material. */
interface ResourceTransaction {
    val partitionVersion:Long
    /** Another namespace in the SAME native transaction and writer snapshot. */
    fun at(partition:PartitionKey,resource:Resource):ResourceTransaction
    fun get(key:String):String?
    fun put(key:String,value:String)
    fun remove(key:String)
    fun names(prefix:String):List<String>
}
interface ResourceStorage {
    /** Storage waits and work happen before finalCommit; rollback if its fence rejects. */
    fun <T> transaction(partition:PartitionKey,resource:Resource,finalCommit:((()->Unit)->Unit),work:(ResourceTransaction)->T):T
}
internal fun partitionId(p:PartitionKey):String {
    val raw=bytes(ExactJson.obj("origin" to ExactJson.text(p.origin.value),"deployment" to ExactJson.text(p.deployment),"account" to ExactJson.text(p.account),"generation" to ExactJson.text(p.generation)))
    return MessageDigest.getInstance("SHA-256").digest(raw).joinToString(""){"%02x".format(it)}
}
/** Separate additive C database; never opens/migrates installed B/provider/playback storage. */
class SQLiteResourceStorage private constructor(context:Context,location:File,private val boundary:(String)->Unit):ResourceStorage,AutoCloseable {
    constructor(context:Context,boundary:(String)->Unit={}):this(context,file(context),boundary)
    companion object {private val locks=ConcurrentHashMap<String,Any>();private val active=ThreadLocal.withInitial{mutableSetOf<String>()};fun file(c:Context)=File(c.noBackupFilesDir,"resource-transport-v1.sqlite");internal fun drafts(c:Context)=SQLiteResourceStorage(c,File(c.noBackupFilesDir,"portable-drafts-v1.sqlite"),{})}
    private val path=location.absolutePath
    private val lock=locks.getOrPut(path){Any()}
    private val helper=object:SQLiteOpenHelper(context,path,null,1,android.database.DatabaseErrorHandler{throw StorageFailure()}) {
        override fun onConfigure(db:SQLiteDatabase){db.execSQL("PRAGMA synchronous=FULL");db.rawQuery("PRAGMA busy_timeout=10000",null).use{it.moveToFirst()}}
        override fun onCreate(db:SQLiteDatabase){db.execSQL("CREATE TABLE versions(scope TEXT PRIMARY KEY,revision INTEGER NOT NULL)");db.execSQL("CREATE TABLE chunks(scope TEXT NOT NULL,resource TEXT NOT NULL,name TEXT NOT NULL,position INTEGER NOT NULL,payload BLOB NOT NULL,PRIMARY KEY(scope,resource,name,position))")}
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){throw StorageFailure()}
    }.apply{setWriteAheadLoggingEnabled(true)}
    override fun <T> transaction(partition:PartitionKey,resource:Resource,finalCommit:((()->Unit)->Unit),work:(ResourceTransaction)->T):T=synchronized(lock) {
        val entered=active.get()
        if(!entered.add(path))throw StorageFailure() // Use ResourceTransaction.at, not nested native transactions.
        try {
        val db=helper.writableDatabase
        val versions=mutableMapOf<String,Long>();val dirty=mutableSetOf<String>()
        fun version(scope:String)=versions.getOrPut(scope){db.rawQuery("SELECT revision FROM versions WHERE scope=?",arrayOf(scope)).use{if(it.moveToFirst())it.getLong(0)else 0L}}
        db.beginTransaction();var ended=false
        try {
            fun view(p:PartitionKey,resource:Resource):ResourceTransaction {
            val scope=partitionId(p);val r=resource.path;val initial=version(scope)
            return object:ResourceTransaction {
                override val partitionVersion=initial
                override fun at(partition:PartitionKey,resource:Resource)=view(partition,resource)
                override fun get(key:String):String? {
                    val out=ByteArrayOutputStream();var seen=false
                    db.rawQuery("SELECT payload FROM chunks WHERE scope=? AND resource=? AND name=? ORDER BY position",arrayOf(scope,r,key)).use{c->while(c.moveToNext()){seen=true;val chunk=c.getBlob(0);if(out.size()+chunk.size>32*1024*1024)throw StorageFailure();out.write(chunk)}}
                    return if(seen)try{Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString()}catch(_:java.nio.charset.CharacterCodingException){throw StorageFailure()}else null
                }
                override fun remove(key:String){dirty.add(scope);db.delete("chunks","scope=? AND resource=? AND name=?",arrayOf(scope,r,key))}
                override fun put(key:String,value:String){
                    val raw=value.toByteArray(Charsets.UTF_8);need(raw.size<=32*1024*1024);remove(key)
                    if(raw.isEmpty())db.execSQL("INSERT INTO chunks VALUES(?,?,?,?,?)",arrayOf(scope,r,key,0,raw))
                    else for(i in raw.indices step 65536)db.execSQL("INSERT INTO chunks VALUES(?,?,?,?,?)",arrayOf(scope,r,key,i/65536,raw.copyOfRange(i,minOf(raw.size,i+65536))))
                }
                override fun names(prefix:String):List<String> = db.rawQuery("SELECT DISTINCT name FROM chunks WHERE scope=? AND resource=? AND substr(name,1,?)=? ORDER BY name",arrayOf(scope,r,prefix.length.toString(),prefix)).use{c->buildList{while(c.moveToNext())add(c.getString(0))}}
            }
            }
            val tx=view(partition,resource)
            boundary("opened");val result=work(tx);boundary("before-commit")
            finalCommit {
                for(scope in dirty)db.execSQL("INSERT OR REPLACE INTO versions VALUES(?,?)",arrayOf<Any>(scope,Math.addExact(version(scope),1)))
                db.setTransactionSuccessful();db.endTransaction();ended=true}
            boundary("after-commit");result
        }finally{if(!ended)db.endTransaction()}
        }finally{entered.remove(path)}
    }
    override fun close()=synchronized(lock){helper.close()}
}
