package org.groovedl.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ProviderFenceTest {
    @Test fun independentProviderHandlesSerializeThroughLeaseAndKeepCipherFormatAndQuality() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext);val pool=Executors.newFixedThreadPool(2)
        val held=CountDownLatch(1);val release=CountDownLatch(1)
        try {
            val a=SessionStore(c);val b=SessionStore(c);a.replace(Profile("synthetic-A","https://example.test/addon","LOSSLESS",JSONObject()))
            val epoch=a.catalogueEpoch();assertEquals(epoch,b.catalogueEpoch())
            val original=c.getSharedPreferences("private_account",0).getString("sealed",null)!!;assertEquals(2,original.split(':').size)
            val owner=pool.submit{a.withCatalogueLease{assertEquals(epoch,b.catalogueEpoch());held.countDown();check(release.await(10,TimeUnit.SECONDS))}}
            assertTrue(held.await(10,TimeUnit.SECONDS));val writer=pool.submit{b.replace(Profile("synthetic-B","https://example.test/addon","HIRES",JSONObject()))}
            try{writer.get(150,TimeUnit.MILLISECONDS);fail("Provider writer crossed local owner lease")}catch(_:java.util.concurrent.TimeoutException){}
            release.countDown();owner.get(10,TimeUnit.SECONDS);writer.get(10,TimeUnit.SECONDS)
            assertNotEquals(epoch,a.catalogueEpoch());assertEquals("synthetic-B",a.get()!!.token);assertEquals("HIRES",a.get()!!.quality)
            val unchanged=a.catalogueEpoch();a.quality("LOW");assertEquals(unchanged,a.catalogueEpoch());assertEquals("LOW",b.get()!!.quality)
            a.rotate("synthetic-B","synthetic-C");assertEquals(unchanged,b.catalogueEpoch());assertEquals("synthetic-C",b.get()!!.token)
            a.withCatalogueLease{try{b.clear();fail("Reentrant writer")}catch(_:UserError){}}
            val reopened=SessionStore(c);assertEquals("synthetic-C",reopened.get()!!.token);reopened.clear();assertNull(a.get());assertNotEquals(unchanged,a.catalogueEpoch())
        }finally{release.countDown();pool.shutdownNow();c.dispose()}
    }
    @Test fun mismatchedOrInterruptedProviderStampBlocksDAndExplicitClearRecovers() {
        val c=MusicFixtureContext(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val a=SessionStore(c);a.replace(Profile("synthetic","https://example.test","LOSSLESS",JSONObject()))
            // Simulate a foreign/stale SharedPreferences cache or interrupted two-file save.
            c.getSharedPreferences("private_account",0).edit().putString("sealed","unrelated-ciphertext").commit()
            try{a.catalogueEpoch();fail()}catch(_:UserError){}
            a.clear();assertNull(a.get());assertTrue(a.catalogueEpoch().isNotBlank())
        }finally{c.dispose()}
    }
}
