package org.groovedl.android

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.ProgressBar
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import java.io.File

class UpdateUi(private val activity:ComponentActivity,private val app:GrooveApplication) {
    private var destroyed=false
    private var resumed=false
    private var checking=false
    private var downloading=false
    private var installOnResume=false
    private var found:AppUpdate?=null
    private var dialog:AlertDialog?=null
    private val permission=activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if(activity.packageManager.canRequestPackageInstalls()){installOnResume=true;if(resumed){installOnResume=false;installReady()}}
        else message("Install permission was not enabled. You can retry from Settings → App updates.")
    }
    fun onResume() {
        resumed=true
        if(installOnResume){installOnResume=false;installReady();return}
        if(found!=null&&dialog?.isShowing!=true){offer(found!!);return}
        if(app.updates.due())check(false)
    }
    fun onPause(){resumed=false}
    fun close(){destroyed=true;dialog?.dismiss()}
    fun settings() {
        if(activity.packageName.endsWith(".pilot")||activity.packageName.endsWith(".physicalpilot")){message("Isolated pilot builds use reviewed manual APK updates. Personal app updates remain separate.");return}
        val options=arrayOf("Check for updates",if(app.updates.automatic)"Automatic checks: On"else"Automatic checks: Off",if(app.updates.previews)"Preview builds: On"else"Preview builds: Off","Install downloaded update","Open GitHub downloads")
        dialog=AlertDialog.Builder(activity).setTitle("App updates · ${app.updates.currentVersion()}").setItems(options){_,which->
            when(which){
                0->check(true)
                1->{app.updates.automatic=!app.updates.automatic;settings()}
                2->{app.updates.previews=!app.updates.previews;found=null;settings()}
                3->installReady()
                4->try { activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(AppUpdate.RELEASES))) }catch(_:Exception){message("No browser is available.")}
            }
        }.setNegativeButton("Done",null).show()
    }
    private fun check(manual:Boolean) {
        if(checking||downloading){if(manual)message("An update check or download is already running.");return}
        checking=true
        val preview=app.updates.previews
        if(manual)dialog=AlertDialog.Builder(activity).setMessage("Checking GitHub for updates…").setNegativeButton("Close",null).show()
        val checkingDialog=if(manual)dialog else null
        app.executor.execute {
            val result=runCatching { app.updates.check() }
            activity.runOnUiThread {
                checking=false;if(destroyed)return@runOnUiThread
                checkingDialog?.dismiss()
                if(preview!=app.updates.previews||(!manual&&!app.updates.automatic))return@runOnUiThread
                result.fold(onSuccess={ update ->
                    found=update
                    if(resumed){if(update!=null)offer(update)else if(manual)message("You're up to date.")}
                },onFailure={if(manual&&resumed)message(if(it is UserError)it.message.orEmpty()else"Could not check for updates.")})
            }
        }
    }
    private fun offer(update:AppUpdate) {
        dialog=AlertDialog.Builder(activity).setTitle("GrooveDL ${update.version}")
            .setMessage(listOf(if(update.preview)"Preview build available"else"Update available",update.notes,"Android will ask you to confirm installation. Your account and library are kept.").filter { it.isNotBlank() }.joinToString("\n\n"))
            .setPositiveButton("Download"){_,_->found=null;download(update)}.setNegativeButton("Later"){_,_->found=null}.show()
    }
    private fun download(update:AppUpdate) {
        if(downloading)return;downloading=true
        val progress=ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply { max=100 }
        val progressDialog=AlertDialog.Builder(activity).setTitle("Downloading ${update.version}").setView(progress).setMessage("Playback can continue while the update downloads.").setNegativeButton("Hide",null).show()
        dialog=progressDialog
        app.executor.execute {
            val result=runCatching { app.updates.download(update){percent->activity.runOnUiThread { if(!destroyed)progress.progress=percent }} }
            activity.runOnUiThread {
                downloading=false;if(destroyed)return@runOnUiThread
                progressDialog.dismiss()
                result.fold(onSuccess={if(resumed)confirmInstall()else found=update},onFailure={message(if(it is UserError)it.message.orEmpty()else"The update download failed.")})
            }
        }
    }
    private fun confirmInstall() {
        dialog=AlertDialog.Builder(activity).setTitle("Update ready").setMessage("The download, package version and signing key have been verified. Installation will restart GrooveDL and may interrupt playback.")
            .setPositiveButton("Install"){_,_->installReady()}.setNegativeButton("Later",null).show()
    }
    private fun installReady() {
        val update=app.updates.staged
        if(update==null){message("No verified download is ready. Check for updates first.");return}
        if(!activity.packageManager.canRequestPackageInstalls()) {
            dialog=AlertDialog.Builder(activity).setTitle("Allow app updates").setMessage("Enable “Allow from this source” for GrooveDL on the next screen, then return here.")
                .setPositiveButton("Open settings"){_,_->try { permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:${activity.packageName}"))) }catch(_:Exception){message("Android's install-permission settings could not be opened.")} }.setNegativeButton("Cancel",null).show()
            return
        }
        app.executor.execute {
            val file=File(activity.cacheDir,"updates/update.apk")
            val result=runCatching { app.updates.validateArchive(file,update);file }
            activity.runOnUiThread {
                if(destroyed||!resumed)return@runOnUiThread
                result.fold(onSuccess={ apk ->
                    try {
                        val uri=FileProvider.getUriForFile(activity,"${activity.packageName}.updates",apk)
                        activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }catch(_:Exception){message("Android's package installer could not be opened.")}
                },onFailure={message(if(it is UserError)it.message.orEmpty()else"The downloaded update is no longer available. Please download it again.")})
            }
        }
    }
    private fun message(value:String){if(!destroyed&&resumed)dialog=AlertDialog.Builder(activity).setMessage(value).setPositiveButton("OK",null).show()}
}
