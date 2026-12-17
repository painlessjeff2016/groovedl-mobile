package org.groovedl.android

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File

/** Every migration fixture has its own storage namespace, even within the disposable test app. */
internal class MusicFixtureContext(base:Context, private val prefix:String="phase-b-"+uuid()):ContextWrapper(base) {
    private val root=File(base.noBackupFilesDir,prefix).apply{check(isDirectory||mkdirs())}
    override fun getNoBackupFilesDir()=File(root,"private").apply{mkdirs()}
    override fun getFilesDir()=File(root,"files").apply{mkdirs()}
    override fun getDataDir()=root
    override fun getSharedPreferences(name:String,mode:Int):SharedPreferences=baseContext.getSharedPreferences(prefix+"-"+name,mode)
    fun dispose() {LocalMusicDatabase.closeOpenHandles(this);root.deleteRecursively();for(name in listOf("library","saved_playlist_index"))baseContext.deleteSharedPreferences(prefix+"-"+name)}
}
internal fun resetMusicTestDb(context:Context) {
    LocalMusicDatabase.closeOpenHandles(context)
    val file=LocalMusicDatabase.file(context)
    if(file.exists())android.database.sqlite.SQLiteDatabase.openDatabase(file.path,null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { db->
        db.beginTransaction()
        try {for(table in listOf("meta","partitions","records","entries","outbox","outbox_entries","sources","source_chunks","recovery","sqlite_sequence"))db.execSQL("DELETE FROM $table");db.setTransactionSuccessful()}finally{db.endTransaction()}
    }
}
