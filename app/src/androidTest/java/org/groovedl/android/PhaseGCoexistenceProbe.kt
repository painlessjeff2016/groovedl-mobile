package org.groovedl.android

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Only the reserved disposable AVD, never an installed phone or the physical APK. */
@RunWith(AndroidJUnit4::class)
class PhaseGCoexistenceProbe {
    @Test fun normalAppSyntheticStateSurvivesSideBySidePilot(){
        val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext
        require(context.packageName=="org.groovedl.android")
        require(InstrumentationRegistry.getArguments().getString("phaseEFixture")=="confirmed")
        val qemu=ProcessBuilder("/system/bin/getprop","ro.kernel.qemu").start();require(qemu.inputStream.bufferedReader().readText().trim()=="1"&&qemu.waitFor(5,TimeUnit.SECONDS)&&qemu.exitValue()==0)
        require(Build.PRODUCT.contains("sdk")&&android.os.Process.myUid()/100000==0)
        val mode=InstrumentationRegistry.getArguments().getString("phaseGCoexistence");require(mode in setOf("seed","verify"))
        val marker=File(context.noBackupFilesDir,"phase-g/coexistence.json")
        val p=PartitionKey(ServerOrigin.parse("https://coexistence.invalid"),"00000000-0000-4000-8000-000000000071","G_SYNTHETIC_COEXISTENCE","00000000-0000-4000-8000-000000000072")
        val db=LocalMusicDatabase(context);val scope=if(mode=="seed")db.partition(p)else db.syncPartitions().single{it.second==p}.first
        val vault=AndroidServerStorage(context).vault;val cipher=AndroidCredentialCipher();val probe=File(context.noBackupFilesDir,"phase-g/coexistence-key.enc")
        fun digest(raw:ByteArray)=MessageDigest.getInstance("SHA-256").digest(raw).joinToString(""){"%02x".format(it)}
        if(mode=="seed"){
            require(!marker.exists()&&db.records(scope,"playlist").isEmpty());marker.parentFile!!.mkdirs()
            val row=FavouriteProjection.catalogue(Row("track","G_SYNTHETIC_COEXISTENCE","G synthetic normal-app sentinel"))
            db.saveLibrary(scope,"favorites",listOf(row));db.replace(scope,"playlist","G_SYNTHETIC_COEXISTENCE","{\"opaque\":true}",List(3){LocalEntry(UUID.randomUUID().toString(),row.storageJson())})
            db.recordHistory(scope,UUID.randomUUID().toString(),row,1000,30000,null)
            SessionStore(context).replace(Profile("G_SYNTHETIC_PROVIDER_TOKEN","https://provider.invalid","LOSSLESS",JSONObject().put("G_SYNTHETIC",true)))
            val issuance=Issuance.parse(ExactJson.obj("token" to JsonValue.Str("d".repeat(64)),"user_id" to JsonValue.Str(p.account),"device_id" to JsonValue.Str(UUID.randomUUID().toString()),"session_kind" to JsonValue.Str("app"),"expires_at" to JsonValue.Null),false)
            assertTrue(vault.save(vault.header().revision,ServerCredential(ServerIdentity(p,issuance.device),issuance.token)))
            probe.writeBytes(cipher.seal("G_SYNTHETIC_KEY_PROOF".toByteArray()))
            PlaybackStore(context){emptyList()}.use{store->store.save(PlaybackSnapshot(listOf(PlaybackEntry(row),PlaybackEntry(row)),1,12345,true,1,listOf(1,0)));store.flush().get(10,TimeUnit.SECONDS)}
            SQLiteResourceStorage(context).use{store->for(resource in Resource.entries)store.transaction(p,resource,{it()}){it.put("G_SYNTHETIC_COEXISTENCE","{\"preserved\":true}")}}
        }
        fun state():String {
            val values=linkedMapOf<String,String>()
            values["uid"]=android.os.Process.myUid().toString();values["installation"]=db.installationId()
            values["unowned"]=db.snapshot(LocalMusicDatabase.UNOWNED,"library","favorites").toString()
            for(collection in listOf("library","playlist","history"))for(record in db.records(scope,collection).sortedBy{it.id})values["$collection/${record.id}"]=record.toString()+db.entries(scope,collection,record.id).toString()
            values["outbox"]=db.outbox(scope).joinToString { it.toString()+db.outboxEntries(scope,it.id).toString() }
            values["provider"]=SessionStore(context).get()!!.json().toString();values["provider_epoch"]=SessionStore(context).catalogueEpoch()
            values["vault"]=digest(File(context.noBackupFilesDir,"groovedl-server-v1/credentials.json").readBytes());assertEquals(p,vault.credential()!!.identity.partition)
            values["key"]=digest(cipher.open(probe.readBytes()));assertEquals(digest("G_SYNTHETIC_KEY_PROOF".toByteArray()),values["key"])
            PlaybackStore(context){emptyList()}.use{values["playback"]=it.latest.json().toString()}
            SQLiteResourceStorage(context).use{store->for(resource in Resource.entries)store.transaction(p,resource,{it()}){tx->values["resource/${resource.path}"]=tx.partitionVersion.toString()+tx.names("").sorted().joinToString{it+"="+tx.get(it)}}}
            return digest(JSONObject(values as Map<*,*>).toString().toByteArray())
        }
        try {
            if(mode=="seed")marker.writeText(JSONObject().put("schema",1).put("digest",state()).toString())
            else assertEquals(JSONObject(marker.readText()).getString("digest"),state())
        }finally{db.close()}
    }
}
