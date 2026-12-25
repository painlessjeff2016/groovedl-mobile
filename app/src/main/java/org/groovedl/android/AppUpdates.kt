package org.groovedl.android

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class AppUpdate(val code:Long,val version:String,val url:String,val sha256:String,val size:Long,val preview:Boolean,val notes:String) {
    companion object {
        const val REPOSITORY="painlessjeff2016/groovedl-mobile"
        const val RELEASES="https://github.com/$REPOSITORY/releases"
        fun assetUrl(value:String):String {
            val uri=try { URI(value) }catch(_:Exception){throw UserError("Invalid update address.")}
            if(uri.scheme!="https"||uri.host!="github.com"||uri.port!=-1||uri.rawUserInfo!=null||uri.rawQuery!=null||uri.rawFragment!=null||uri.normalize().rawPath!=uri.rawPath||
                !uri.rawPath.matches(Regex("/$REPOSITORY/releases/download/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+")))throw UserError("The update is not hosted in the app's GitHub project.")
            return value
        }
        fun parse(json:JSONObject):AppUpdate {
            val number=json.opt("versionCode")
            val code=(number as? Number)?.toLong()?:0
            val size=json.optLong("size",0)
            val hash=json.optString("sha256").lowercase()
            val version=json.optString("versionName")
            if(json.optInt("schema")!=1||code !in 1..Int.MAX_VALUE.toLong()||number.toString()!=code.toString()||size !in 1..100*1024*1024L||
                !hash.matches(Regex("[0-9a-f]{64}"))||version.isBlank()||version.length>100)throw UserError("The update manifest is invalid.")
            val url=assetUrl(json.optString("url"));if(!url.endsWith(".apk"))throw UserError("The update does not point to an APK.")
            return AppUpdate(code,version,url,hash,size,json.optBoolean("preview"),json.optString("notes").take(5000))
        }
        fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        fun sameSigners(installed:Set<String>,downloaded:Set<String>)=installed.isNotEmpty()&&installed==downloaded
    }
}

/** Public GitHub requests use their own unauthenticated client, never Eclipse's media client. */
class AppUpdates(private val context:Context) {
    private val prefs=context.getSharedPreferences("app_updates",Context.MODE_PRIVATE)
    private val client=OkHttpClient.Builder().connectTimeout(15,TimeUnit.SECONDS).readTimeout(30,TimeUnit.SECONDS).callTimeout(180,TimeUnit.SECONDS).followRedirects(true).followSslRedirects(false).build()
    @Volatile var staged:AppUpdate?=null;private set
    private val busy=AtomicBoolean(false)
    private val directory=File(context.cacheDir,"updates")
    var automatic:Boolean
        get()=!context.packageName.endsWith(".pilot")&&!context.packageName.endsWith(".physicalpilot")&&prefs.getBoolean("automatic",true)
        set(value){prefs.edit().putBoolean("automatic",value).apply()}
    var previews:Boolean
        get()=prefs.getBoolean("previews",true)
        set(value){prefs.edit().putBoolean("previews",value).putLong("last_check",0).apply()}
    @Suppress("DEPRECATION")
    private fun installed()=context.packageManager.getPackageInfo(context.packageName,signatureFlags())
    @Suppress("DEPRECATION")
    private fun signatureFlags()=if(Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    @Suppress("DEPRECATION")
    private fun version(info:PackageInfo)=if(Build.VERSION.SDK_INT>=28)info.longVersionCode else info.versionCode.toLong()
    fun currentVersion()=installed().versionName.orEmpty()
    fun currentCode()=version(installed())
    fun due(now:Long=System.currentTimeMillis()):Boolean {
        val last=prefs.getLong("last_check",0)
        return automatic&&(last==0L||now<last||now-last>=6*60*60*1000)
    }
    private fun request(url:String)=Request.Builder().url(url).header("User-Agent","GrooveDL-Mobile/${currentVersion()}").header("Accept","application/vnd.github+json").build()
    private fun text(url:String,limit:Int):String=client.newCall(request(url)).execute().use { response ->
        if(!response.isSuccessful)throw UserError(when(response.code){404->"No downloadable builds have been published yet.";403,429->"GitHub update checks are rate limited. Try again later.";else->"GitHub returned HTTP ${response.code}."})
        val body=response.body?:throw UserError("The update response was empty.")
        body.byteStream().use { input ->
            val bytes=input.readNBytesCompat(limit+1)
            if(bytes.size>limit)throw UserError("The update response is too large.")
            String(bytes,Charsets.UTF_8)
        }
    }
    fun check():AppUpdate? {
        val includePreviews=previews
        prefs.edit().putLong("last_check",System.currentTimeMillis()).apply()
        try {
            val releases=JSONArray(text("https://api.github.com/repos/${AppUpdate.REPOSITORY}/releases?per_page=30",2*1024*1024)).objects()
            var best:AppUpdate?=null
            for(release in releases.filter { !it.optBoolean("draft")&&(includePreviews||!it.optBoolean("prerelease")) }.take(10)) {
                val assets=release.optJSONArray("assets")?.objects().orEmpty()
                val manifest=assets.find { it.optString("name")=="update.json" }?:continue
                val manifestUrl=AppUpdate.assetUrl(manifest.optString("browser_download_url"))
                val update=AppUpdate.parse(JSONObject(text(manifestUrl,32768)))
                if(update.preview!=release.optBoolean("prerelease"))throw UserError("The update channel does not match its release.")
                if(update.url.substringBeforeLast('/')!=manifestUrl.substringBeforeLast('/')||assets.none { it.optString("browser_download_url")==update.url&&it.optLong("size")==update.size })throw UserError("The release APK does not match its manifest.")
                if(update.code>currentCode()&&(best==null||update.code>best.code))best=update
            }
            return best
        }catch(e:UserError){throw e}catch(_:Exception){throw UserError("Could not check for updates. Check your connection.")}
    }
    fun download(update:AppUpdate,progress:(Int)->Unit={}):File {
        if(!busy.compareAndSet(false,true))throw UserError("An update is already downloading.")
        val partial=File(directory,"download.part.apk");val ready=File(directory,"update.apk")
        try {
            if(!directory.isDirectory&&!directory.mkdirs())throw UserError("Could not create the update folder.")
            AppUpdate.assetUrl(update.url)
            client.newCall(request(update.url)).execute().use { response ->
                if(!response.isSuccessful)throw UserError("Could not download the update (HTTP ${response.code}).")
                val body=response.body?:throw UserError("The downloaded update was empty.")
                val hash=MessageDigest.getInstance("SHA-256");var count=0L;var last=-1
                body.byteStream().use { input -> partial.outputStream().use { output ->
                    val buffer=ByteArray(32768)
                    while(true){val n=input.read(buffer);if(n<0)break;count+=n;if(count>update.size)throw UserError("The update is larger than expected.");hash.update(buffer,0,n);output.write(buffer,0,n)
                        val percent=(count*100/update.size).toInt();if(percent!=last){last=percent;progress(percent)}
                    }
                } }
                val digest=hash.digest().joinToString(""){"%02x".format(it)}
                if(count!=update.size||digest!=update.sha256)throw UserError("The download was incomplete or its checksum did not match. Please retry.")
            }
            validateArchive(partial,update)
            if(!partial.renameTo(ready))throw UserError("Could not save the verified update.")
            staged=update
            return ready
        }catch(e:UserError){throw e}catch(_:Exception){throw UserError("Could not download the update. Check your connection and free storage.")}
        finally { partial.delete();busy.set(false) }
    }
    @Suppress("DEPRECATION")
    private fun signers(info:PackageInfo):Set<String> {
        val signatures=if(Build.VERSION.SDK_INT>=28)info.signingInfo?.apkContentsSigners else info.signatures
        return signatures?.map { AppUpdate.hash(it.toByteArray()) }?.toSet().orEmpty()
    }
    fun validateArchive(file:File,update:AppUpdate) {
        val archive=context.packageManager.getPackageArchiveInfo(file.absolutePath,signatureFlags())?:throw UserError("Android could not read the update APK.")
        if(archive.packageName!=context.packageName||version(archive)!=update.code||archive.versionName!=update.version||update.code<=currentCode())throw UserError("This APK is not a newer version of GrooveDL Mobile.")
        if(!AppUpdate.sameSigners(signers(installed()),signers(archive)))throw UserError("This update has a different signing key and cannot update this installation.")
    }
}

private fun java.io.InputStream.readNBytesCompat(limit:Int):ByteArray {
    val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
    while(output.size()<limit){val n=read(buffer,0,minOf(buffer.size,limit-output.size()));if(n<0)break;output.write(buffer,0,n)}
    return output.toByteArray()
}
