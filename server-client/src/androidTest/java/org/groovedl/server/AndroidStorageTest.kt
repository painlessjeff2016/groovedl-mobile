package org.groovedl.server

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AndroidStorageTest {
    private fun root() = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
        "phase-a-synthetic-" + UUID.randomUUID()).apply { check(mkdirs()) }
    private fun credential(): ServerCredential = ServerCredential(ServerIdentity(PartitionKey(ServerOrigin.parse("https://example.test"),
        "00000000-0000-4000-8000-000000000010","synthetic-user","00000000-0000-4000-8000-000000000011"),
        "synthetic-device"),BearerToken.parse("a".repeat(64)))
    @Test fun actualKeystoreAndPrivateAtomicFileRoundTrip() {
        val root=root();val alias="groovedl.server.test."+UUID.randomUUID()
        val keys=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
        try {
            val a=AtomicCredentialVault(PrivateAtomicBlob(File(root,"credential")),AndroidCredentialCipher(alias))
            val b=AtomicCredentialVault(PrivateAtomicBlob(File(root,"credential")),AndroidCredentialCipher(alias))
            assertTrue(a.save(0,credential()));assertFalse(b.save(0,credential()))
            assertEquals("synthetic-user",b.credential()!!.identity.partition.account)
            assertFalse(File(root,"credential").readText().contains("a".repeat(64)))
            assertNull(keys.getKey(alias,null).encoded)
            assertTrue(b.save(1,null));assertNull(a.credential());assertEquals(1,a.header().owners.size)
        } finally { keys.deleteEntry(alias);root.deleteRecursively() }
    }
    @Test fun keystoreLossDoesNotRegenerateInstallationOrPreventDisable() {
        val root=root();val alias="groovedl.server.test."+UUID.randomUUID()
        val keys=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
        try {
            val identity=InstallationIdentity(PrivateAtomicBlob(File(root,"installation"))).get()
            val vault=AtomicCredentialVault(PrivateAtomicBlob(File(root,"credential")),AndroidCredentialCipher(alias))
            assertTrue(vault.save(0,credential()));keys.deleteEntry(alias)
            try {vault.credential();fail("Missing key must fail closed")}catch(_:StorageFailure){}
            assertTrue(vault.save(vault.header().revision,null));assertNull(vault.credential())
            assertFalse(keys.containsAlias(alias))
            assertEquals(identity,InstallationIdentity(PrivateAtomicBlob(File(root,"installation"))).get())
        } finally {keys.deleteEntry(alias);root.deleteRecursively()}
    }
    @Test fun factoryOnlyUsesItsOwnNoBackupDirectory() {
        val root=root();val base=InstrumentationRegistry.getInstrumentation().targetContext
        val context=object:ContextWrapper(base){override fun getNoBackupFilesDir():File=root}
        val sentinel=File(root,"provider-sentinel").apply {writeText("unchanged")}
        try {
            val storage=AndroidServerStorage(context);val id=storage.installationId()
            assertTrue(storage.vault.save(0,credential()));assertTrue(storage.vault.save(1,null))
            assertEquals(id,storage.installationId());assertEquals("unchanged",sentinel.readText())
            assertTrue(File(root,"groovedl-server-v1/credentials.json").exists())
        } finally {root.deleteRecursively()}
    }
}
