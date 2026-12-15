package org.groovedl.android

import android.content.Context
import org.json.JSONArray

class LibraryStore(context: Context) {
    val tasteRevision=java.util.concurrent.atomic.AtomicLong(0)
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    init {
        if(!prefs.contains("mix_legacy_at")) prefs.edit()
            .putLong("mix_legacy_at",System.currentTimeMillis())
            .putString("mix_legacy_recent",prefs.getString("recent","[]")).apply()
    }
    @Synchronized fun mixRecent(now:Long=System.currentTimeMillis()):List<Row> = try {
        if(now-prefs.getLong("mix_legacy_at",0) !in 0..30*86_400_000L) emptyList()
        else JSONArray(prefs.getString("mix_legacy_recent","[]")).objects().map { Row.saved(it) }
    } catch(_:Exception){emptyList()}
    @Synchronized fun list(key: String): List<Row> = try { JSONArray(prefs.getString(key, "[]")).objects().map { Row.saved(it) } } catch (_: Exception) { emptyList() }
    @Synchronized fun save(key: String, rows: List<Row>) { prefs.edit().putString(key, JSONArray().apply { rows.take(500).forEach { put(it.json()) } }.toString()).apply() }
    @Synchronized fun toggle(key: String, row: Row): Boolean {
        val old = list(key); val added = old.none { it.key == row.key }
        save(key, if (added) listOf(row) + old else old.filter { it.key != row.key }); if(key=="favorites"||key=="artists")tasteRevision.incrementAndGet(); return added
    }
    @Synchronized fun recent(row: Row) { save("recent", listOf(row) + list("recent").filter { it.key != row.key }) }
    @Synchronized fun history(): List<ListenEvent> = try {
        JSONArray(prefs.getString("listening_history","[]")).objects().mapNotNull { try { ListenEvent.parse(it) } catch(_:Exception){null} }.take(1000)
    } catch(_:Exception){emptyList()}
    @Synchronized fun listened(row: Row, at: Long, heardMs: Long) {
        val events=listOf(ListenEvent(row,at,heardMs))+history()
        prefs.edit().putString("listening_history",JSONArray().apply { events.take(1000).forEach { put(it.json()) } }.toString()).apply()
        tasteRevision.incrementAndGet()
    }
    fun find(key: String): Row? = sequenceOf("favorites", "artists", "recent", "albums", "queue").flatMap { list(it).asSequence() }.firstOrNull { it.key == key }
}
