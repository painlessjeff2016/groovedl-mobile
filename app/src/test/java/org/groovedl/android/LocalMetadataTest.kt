package org.groovedl.android

import org.groovedl.server.ExactJson
import org.groovedl.server.JsonValue
import org.junit.Assert.*
import org.junit.Test

class LocalMetadataTest {
    @Test fun opaqueNumbersObjectsAndArtistExtensionsSurviveEdits() {
        val raw="""{"kind":"track","id":"youtube:opaque:abc","title":"Échos 🎵","artistRefs":[{"id":"tido:artist:opaque","name":"Band","extension":{"n":9223372036854775807}}],"future":{"n":9007199254740993,"zero":-0,"decimal":1.00000000000000000001}}"""
        val row=Row.storageSaved(raw)
        val saved=row.copy(title="Edited").storageJson()
        assertTrue(saved.contains("9223372036854775807"));assertTrue(saved.contains("9007199254740993"))
        assertTrue(saved.contains("\"zero\":-0"));assertTrue(saved.contains("1.00000000000000000001"))
        assertEquals("youtube:opaque:abc",Row.storageSaved(saved).id)
        assertEquals(row.artists,Row.storageSaved(saved).artists)
        assertEquals(row.copy(title="Edited"),Row.storageSaved(saved))
    }
    @Test fun malformedLocalIdentitiesAreRejectedRatherThanCoercedOrMapped() {
        for(raw in listOf("""{"kind":"track","id":42,"title":"Bad"}""","""{"kind":"future","id":"x","title":"Bad"}""","""{"kind":"track","id":"x","id":"y","title":"Bad"}""")) {
            try{Row.storageSaved(raw);fail("Unsupported row accepted")}catch(_:Exception){}
        }
    }
    @Test fun opaquePrivateNumberObjectStaysAnObject() {
        val field="$"+"serde_json::private::Number"
        val raw="""{"kind":"track","id":"native","title":"Song","opaque":{"KEY":"9007199254740993"}}""".replace("KEY",field)
        val saved=Row.storageSaved(raw).storageJson()
        val root=ExactJson.parse(saved) as JsonValue.Obj
        assertTrue(root.fields["opaque"] is JsonValue.Obj)
    }
}
