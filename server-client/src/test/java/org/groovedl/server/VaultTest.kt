package org.groovedl.server

import org.junit.Assert.*
import org.junit.Test

class VaultTest {
    private fun credential(user:String="opaque-user")=ServerCredential(ServerIdentity(PartitionKey(origin,deployment,user,generation),deviceA),BearerToken.parse("a".repeat(64)))
    @Test fun encryptedCasAndNoProviderStorageReference() {
        val blob=MemoryBlob();val vault=AtomicCredentialVault(blob,TestCipher());val c=credential()
        assertTrue(vault.save(0,c));assertFalse(vault.save(0,credential("different")))
        assertEquals("opaque-user",vault.credential()!!.identity.partition.account)
        assertFalse(blob.bytes!!.toString(Charsets.UTF_8).contains("a".repeat(64)))
        assertTrue(vault.save(1,null));assertNull(vault.credential());assertFalse(vault.header().enabled)
        assertTrue(c.identity.partition in vault.header().owners)
    }
    @Test fun keyLossStillAllowsDurableDisableAndKeepsInstallation() {
        val blob=MemoryBlob();val cipher=TestCipher();val vault=AtomicCredentialVault(blob,cipher)
        val installationBlob=MemoryBlob();val installation=InstallationIdentity(installationBlob).get()
        assertTrue(vault.save(0,credential()));cipher.lost=true
        rejected<StorageFailure>{vault.credential()};assertTrue(vault.save(1,null))
        assertNull(vault.credential());assertEquals(installation,InstallationIdentity(installationBlob).get())
    }
    @Test fun failedWritesAndUncertainCommittedWritesAreVisible() {
        val blob=MemoryBlob();val vault=AtomicCredentialVault(blob,TestCipher())
        blob.failBefore=true;rejected<StorageFailure>{vault.save(0,credential())};assertEquals(0L,vault.header().revision)
        blob.failBefore=false;blob.failAfter=true;rejected<StorageFailure>{vault.save(0,credential())}
        assertEquals(1L,vault.header().revision);assertTrue(vault.header().enabled)
        blob.failAfter=false;assertTrue(vault.save(1,null));assertNull(vault.credential())
    }
    @Test fun crossInstanceCasAndTamperingFailClosed() {
        val blob=MemoryBlob();val cipher=TestCipher();val a=AtomicCredentialVault(blob,cipher);val b=AtomicCredentialVault(blob,cipher)
        assertTrue(a.save(0,credential()));assertFalse(b.save(0,credential("B")))
        val parsed=ExactJson.parse(blob.bytes!!).objectFields().toMutableMap()
        parsed["sealed"]=ExactJson.text(java.util.Base64.getEncoder().encodeToString(ByteArray(32)))
        blob.bytes=ExactJson.encode(JsonValue.Obj(parsed)).toByteArray()
        rejected<StorageFailure>{a.credential()}
        assertTrue(a.save(a.header().revision,null))
    }
    @Test fun installationIsImmutableAndCorruptionDoesNotRegenerate() {
        val blob=MemoryBlob();val a=InstallationIdentity(blob).get();assertEquals(a,InstallationIdentity(blob).get())
        blob.bytes="corrupt".toByteArray();rejected<StorageFailure>{InstallationIdentity(blob).get()}
        assertEquals("corrupt",blob.bytes!!.toString(Charsets.UTF_8))
    }
    @Test fun cooldownPersistsWithoutDecryptingCredential() {
        val blob=MemoryBlob();val cipher=TestCipher();val a=AtomicCredentialVault(blob,cipher)
        a.save(0,credential());cipher.lost=true
        assertTrue(a.cooldown(1,origin,Long.MAX_VALUE));assertEquals(Long.MAX_VALUE,a.header().cooldowns[origin])
        assertTrue(a.cooldown(2,origin,0));assertFalse(a.header().cooldowns.containsKey(origin))
    }
}
