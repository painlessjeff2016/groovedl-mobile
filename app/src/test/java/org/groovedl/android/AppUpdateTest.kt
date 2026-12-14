package org.groovedl.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AppUpdateTest {
    private fun manifest()=JSONObject().put("schema",1).put("versionCode",8).put("versionName","0.1.0-alpha8").put("size",1234)
        .put("sha256","ab".repeat(32)).put("preview",true).put("url","https://github.com/${AppUpdate.REPOSITORY}/releases/download/v0.1.0-alpha8/groovedl.apk")
    @Test fun validManifestRetainsCodeChannelAndChecksum() {
        val update=AppUpdate.parse(manifest());assertEquals(8L,update.code);assertEquals(1234L,update.size);assertTrue(update.preview);assertEquals("ab".repeat(32),update.sha256)
    }
    @Test fun nonIntegralOrInvalidVersionCodesAreRejected() {
        for(value in listOf(0,-1,8.5,"8",Long.MAX_VALUE))rejected { AppUpdate.parse(manifest().put("versionCode",value)) }
    }
    @Test fun invalidSizesAndHashesAreRejected() {
        for(value in listOf(0,-1,101*1024*1024))rejected { AppUpdate.parse(manifest().put("size",value)) }
        rejected { AppUpdate.parse(manifest().put("sha256","oops")) }
    }
    @Test fun assetMustBeAnApkInThisProjectsRelease() {
        for(value in listOf("http://github.com/${AppUpdate.REPOSITORY}/releases/download/v8/app.apk","https://evil.example/app.apk","https://github.com/somebody/other/releases/download/v8/app.apk","https://github.com/${AppUpdate.REPOSITORY}/releases/download/v8/app.apk?token=secret","https://github.com/${AppUpdate.REPOSITORY}/releases/download/v8/update.json"))rejected { AppUpdate.parse(manifest().put("url",value)) }
    }
    @Test fun embeddedCredentialsFragmentsAndTraversalAreRejected() {
        for(value in listOf("https://user@github.com/${AppUpdate.REPOSITORY}/releases/download/v8/app.apk","https://github.com/${AppUpdate.REPOSITORY}/releases/download/v8/app.apk#fragment","https://github.com/${AppUpdate.REPOSITORY}/releases/download/../app.apk"))rejected { AppUpdate.assetUrl(value) }
    }
    @Test fun signingKeysMustMatchExactlyAndNeverBeEmpty() {
        assertTrue(AppUpdate.sameSigners(setOf("one"),setOf("one")))
        assertFalse(AppUpdate.sameSigners(emptySet(),emptySet()));assertFalse(AppUpdate.sameSigners(setOf("one"),setOf("two")))
        assertFalse(AppUpdate.sameSigners(setOf("one","two"),setOf("one")))
    }
    private fun rejected(block:()->Unit){try { block();fail("Expected an invalid update to be rejected") }catch(_:UserError){} }
}
