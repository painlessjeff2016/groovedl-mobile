package org.groovedl.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogTest {
    @Test fun rejectsUnsafeProviderAddresses() {
        for (url in listOf("http://example.com", "https://user:password@example.com", "https://example.com/?token=secret", "file:///tmp/account")) {
            try { UrlPolicy.base(url); fail(url) } catch (_: UserError) { }
        }
        assertEquals("https://example.com/config", UrlPolicy.base("https://example.com/config/manifest.json"))
    }
    @Test fun headersCanOnlyUseExactHttpsOrigin() {
        assertTrue(UrlPolicy.sameOrigin("https://addon.example/proxy", "https://addon.example/config"))
        assertFalse(UrlPolicy.sameOrigin("https://addon.example.evil.test/a", "https://addon.example"))
        assertFalse(UrlPolicy.sameOrigin("http://addon.example/a", "https://addon.example"))
        assertFalse(UrlPolicy.sameOrigin("https://addon.example:444/a", "https://addon.example"))
    }
    @Test fun catalogPreservesRecordingIdsAndAlbumMetadata() {
        val parent = JSONObject("""{"title":"Album","artist":"Creed","artworkURL":"https://art.example/cover"}""")
        val row = Row.catalog(JSONObject("""{"id":"radio:opaque-id","title":"Torn","duration":385.75}"""), "track", parent)
        assertEquals("track:radio:opaque-id",row.key);assertEquals(385750L,row.duration)
        assertEquals("Album",row.album);assertEquals("Creed",row.artist);assertEquals(row,Row.saved(row.json()))
    }
    @Test fun profileImportValidatesSchemaAndToken() {
        val input=JSONObject("""{"schema":1,"accountToken":"fixture-token","addonUrl":"https://addon.example/manifest.json","quality":"LOSSLESS"}""")
        val p=Profile.parse(input);assertEquals("https://addon.example",p.base)
        input.put("accountToken","bad token");try{Profile.parse(input);fail()}catch(_:UserError){}
    }
    @Test fun catalogRejectsNonHttpsArtwork() {
        val r=Row.catalog(JSONObject("""{"id":"1","title":"Song","artworkURL":"file:///data/private"}"""),"track")
        assertEquals("",r.artwork)
    }
}
