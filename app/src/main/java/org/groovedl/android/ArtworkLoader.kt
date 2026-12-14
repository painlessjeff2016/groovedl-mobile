package org.groovedl.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class ArtworkLoader(private val client: OkHttpClient) {
    private val executor = Executors.newFixedThreadPool(2)
    private val handler = Handler(Looper.getMainLooper())
    private val calls = ConcurrentHashMap.newKeySet<Call>()
    private val cache = object : LruCache<String, Bitmap>(24*1024*1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    @Volatile private var closed = false
    fun load(view: ImageView, url: String, maxPixels: Int = 512) {
        val cacheKey = "$maxPixels:$url"
        view.tag = url
        if (url.isBlank() || closed) return
        cache.get(cacheKey)?.let { view.setImageBitmap(it); return }
        val target = WeakReference(view)
        executor.execute {
            if (closed || target.get()?.tag != url) return@execute
            var call: Call? = null
            try {
                call = client.newCall(Request.Builder().url(UrlPolicy.https(url)).build()); calls.add(call)
                val bytes = call.execute().use { response ->
                    if (!response.isSuccessful) return@execute
                    response.body?.byteStream()?.use { input ->
                        val output=ByteArrayOutputStream(); val buffer=ByteArray(8192)
                        while (true) {
                            val n=input.read(buffer); if(n<0)break
                            if(output.size()+n>4*1024*1024)throw IOException("Artwork too large")
                            output.write(buffer,0,n)
                        }
                        output.toByteArray()
                    } ?: return@execute
                }
                val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
                if (options.outWidth<=0 || options.outHeight<=0) return@execute
                options.inSampleSize=1
                while (options.outWidth/options.inSampleSize>maxPixels || options.outHeight/options.inSampleSize>maxPixels) options.inSampleSize*=2
                options.inJustDecodeBounds=false
                val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size,options) ?: return@execute
                if (!closed) {
                    cache.put(cacheKey,bitmap)
                    handler.post { if(!closed) target.get()?.let { if(it.tag==url)it.setImageBitmap(bitmap) } }
                }
            } catch (_: Exception) { /* Optional artwork must never prevent browsing or audio. */ }
            finally { call?.let { calls.remove(it) } }
        }
    }
    fun close() { closed=true; calls.forEach { it.cancel() }; calls.clear(); executor.shutdownNow(); cache.evictAll() }
}
