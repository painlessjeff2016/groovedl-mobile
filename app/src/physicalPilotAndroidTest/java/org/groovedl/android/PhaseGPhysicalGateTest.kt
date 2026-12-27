package org.groovedl.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.groovedl.server.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhaseGPhysicalGateTest {
    @Test fun isolatedTargetHasNoAutomaticUpdatesOrPublicResourceAccess(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("org.groovedl.android.physicalpilot",context.packageName)
        assertEquals("org.groovedl.android.physicalpilot.test",InstrumentationRegistry.getInstrumentation().context.packageName)
        val pm=context.packageManager
        assertNull(pm.getPackageInfo(context.packageName,0).sharedUserId)
        val providers=pm.getPackageInfo(context.packageName,android.content.pm.PackageManager.GET_PROVIDERS).providers!!.map{it.authority}.toSet()
        assertEquals(setOf(context.packageName+".updates",context.packageName+".androidx-startup"),providers)
        val normal=try{pm.getApplicationInfo("org.groovedl.android",0)}catch(_:android.content.pm.PackageManager.NameNotFoundException){null}
        if(normal!=null){assertNotEquals(normal.uid,pm.getApplicationInfo(context.packageName,0).uid);assertNotEquals(normal.uid,pm.getApplicationInfo(context.packageName+".test",0).uid)}
        // Exercise the same credential alias under the pilot UID. The AVD's normal-app
        // probe must still decrypt its existing key proof and retain its vault bytes.
        val cipher=AndroidCredentialCipher();val proof="G_SYNTHETIC_PILOT_OWN_KEY".toByteArray()
        assertArrayEquals(proof,cipher.open(cipher.seal(proof)))
        assertFalse(AppUpdates(context).automatic)
        for(ip in listOf("10.1.2.3","172.16.0.1","192.168.1.2","fd01::1"))assertTrue(PhaseGPrivatePolicy.privateAddress(java.net.InetAddress.getByName(ip)))
        for(ip in listOf("127.0.0.1","169.254.1.1","8.8.8.8","::1","fe80::1","fec0::1"))assertFalse(PhaseGPrivatePolicy.privateAddress(java.net.InetAddress.getByName(ip)))
        val api=(context.applicationContext as GrooveApplication).api
        try{api.verify("G_SYNTHETIC_NOT_A_REAL_TOKEN");fail("Provider network must be blocked before I/O")}catch(e:UserError){assertTrue(e.message!!.contains("forbids provider"))}
        val manager=ServerSessionManager(AndroidServerStorage(context).vault,HttpsServerTransport())
        assertFalse(manager.liveSynchronizationAllowed)
        try{manager.resourceAccess();fail("Public resource access must remain closed")}catch(_:LiveSynchronizationDisabled){}
    }
}
