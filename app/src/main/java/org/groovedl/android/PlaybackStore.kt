package org.groovedl.android

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** One ordered writer prevents an older async save from replacing a newer seek or queue clear. */
class PlaybackStore(context:Context,legacy:()->List<Row>) : AutoCloseable {
    private val file=AtomicFile(File(context.filesDir,"playback-state.json"))
    private val writer=Executors.newSingleThreadExecutor()
    @Volatile var latest:PlaybackSnapshot=load(legacy);private set
    @Volatile private var persisted:PlaybackSnapshot?=latest.takeIf { file.baseFile.exists() }
    private fun load(legacy:()->List<Row>):PlaybackSnapshot {
        // An explicit empty checkpoint is a cleared queue, not a reason to resurrect legacy data.
        if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return PlaybackSnapshot.legacy(legacy())
        return try {
            file.openRead().use { input ->
                val bytes=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                while(true){val n=input.read(buffer);if(n<0)break;require(bytes.size()+n<=4*1024*1024);bytes.write(buffer,0,n)}
                PlaybackSnapshot.parse(org.json.JSONObject(bytes.toString("UTF-8")))
            }
        }catch(_:Exception){Log.w("PlaybackStore","Could not read the playback checkpoint.");PlaybackSnapshot.EMPTY}
    }
    @Synchronized fun save(value:PlaybackSnapshot) {
        if(value==latest&&value==persisted)return
        latest=value
        writer.execute {
            try {
                val bytes=value.json().toString().toByteArray(Charsets.UTF_8)
                require(bytes.size<=4*1024*1024&&value.entries.size<=10000)
                val output=file.startWrite()
                try { output.write(bytes);file.finishWrite(output);persisted=value }
                catch(error:Exception){file.failWrite(output);throw error}
            }catch(_:Exception){Log.w("PlaybackStore","Could not save playback; the previous on-disk checkpoint was retained.")}
        }
    }
    /** Barrier for tests/off-main lifecycle verification; playback never waits for disk on the main thread. */
    fun flush():Future<*> = writer.submit { }
    override fun close(){writer.shutdown()}
}
