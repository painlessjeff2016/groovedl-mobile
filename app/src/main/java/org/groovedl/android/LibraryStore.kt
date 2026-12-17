package org.groovedl.android

import android.content.Context

/** Existing app facade; storage is transactional and never inferred from provider/server login. */
class LibraryStore(context:Context, val scope:String=LocalMusicDatabase.UNOWNED) {
    val database=LocalMusicDatabase(context)
    val tasteRevision=java.util.concurrent.atomic.AtomicLong(0)
    fun mixRecent(now:Long=System.currentTimeMillis()):List<Row> = if(scope==LocalMusicDatabase.UNOWNED)database.mixRecent(now)else emptyList()
    fun list(key:String):List<Row> = database.library(scope,key)
    fun save(key:String,rows:List<Row>) {database.saveLibrary(scope,key,rows)}
    fun toggle(key:String,row:Row):Boolean = database.toggle(scope,key,row).also {if(key=="favorites"||key=="artists")tasteRevision.incrementAndGet()}
    fun recent(row:Row) {database.recent(scope,row)}
    fun history():List<ListenEvent> = database.records(scope,"history").map { record->
        val o=jsonObject(record.payload)
        ListenEvent(Row.storageSaved(org.groovedl.server.ExactJson.encode(o.getValue("track"))),o.number("at_ms"),o.number("heard_ms"))
    }.sortedByDescending {it.at}.take(1000) // Scoring view only; durable history/outbox is never evicted.
    fun listened(row:Row,at:Long,heardMs:Long) { record(QualifiedListen(uuid(),row,at,heardMs,null)) }
    fun record(event:QualifiedListen) {
        database.recordHistory(scope,event.id,event.row,event.at,event.heardMs,event.durationMs,queueContext=event.context)
        tasteRevision.incrementAndGet()
    }
    fun find(key:String):Row?=sequenceOf("favorites","artists","recent","albums","queue").flatMap{list(it).asSequence()}.firstOrNull{it.key==key}
}
