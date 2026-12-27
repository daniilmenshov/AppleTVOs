package dev.kinotv.core

import dev.kinotv.core.model.JsonCodec
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.LayoutJson
import dev.kinotv.core.model.LayoutValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutTest {

    @Test
    fun fixtureLayoutV1DecodesAndRoundTrips() {
        val raw = javaClass.classLoader!!.getResource("fixtures/layout-v1.json")!!.readText(Charsets.UTF_8)
        val result = LayoutJson.decodeAndValidate(raw)
        assertTrue("Expected Valid, got $result", result is LayoutValidationResult.Valid)
        val layout = (result as LayoutValidationResult.Valid).layout
        assertEquals(1, layout.schemaVersion)
        assertEquals(6, layout.currentProfile().pins.size)

        val encoded = LayoutJson.encode(layout)
        val redecoded = LayoutJson.decodeAndValidate(encoded)
        assertTrue(redecoded is LayoutValidationResult.Valid)
        assertEquals(layout, (redecoded as LayoutValidationResult.Valid).layout)
    }

    @Test
    fun t10_futureSchema99IsRejectedReadOnly() {
        val json = """{"schemaVersion": 99, "futureField": true}"""
        val result = LayoutJson.decodeAndValidate(json)
        assertTrue(result is LayoutValidationResult.FutureSchema)
        assertEquals(99, (result as LayoutValidationResult.FutureSchema).schemaVersion)
    }

    @Test
    fun t11_duplicatePinIdsRejected() {
        val raw = """
            {
              "schemaVersion": 1,
              "onboarded": true,
              "locale": "ru",
              "activeProfile": "home",
              "profiles": [{
                "id": "home",
                "title": "Дом",
                "pins": [
                  "app:com.netflix.ninja",
                  "app:com.netflix.ninja",
                  null,
                  null,
                  null,
                  "local:settings"
                ]
              }]
            }
        """.trimIndent()
        val result = LayoutJson.decodeAndValidate(raw)
        assertTrue(result is LayoutValidationResult.Invalid)
    }

    @Test
    fun nestedFolderAndOversizedJsonRejected() {
        val nested = """
            {
              "schemaVersion": 1,
              "onboarded": true,
              "locale": "ru",
              "activeProfile": "home",
              "profiles": [{
                "id": "home",
                "title": "Дом",
                "pins": ["folder:f1", null, null, null, null, "local:settings"],
                "folders": [{"id": "f1", "title": "A", "items": ["folder:f2"]}]
              }]
            }
        """.trimIndent()
        assertTrue(LayoutJson.decodeAndValidate(nested) is LayoutValidationResult.Invalid)

        val huge = " ".repeat(Layout.MAX_JSON_BYTES + 10)
        assertTrue(LayoutJson.decodeAndValidate(huge) is LayoutValidationResult.Invalid)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun fixtureScreensJsonHasAll27BoardsAndValidNodes() {
        val raw = javaClass.classLoader!!.getResource("fixtures/screens.json")!!.readText(Charsets.UTF_8)
        val root = JsonCodec.parse(raw) as Map<String, Any?>
        val screens = root["screens"] as List<Map<String, Any?>>
        assertEquals(27, screens.size)
        for (s in screens) {
            val id = s["id"] as String
            val focus = s["focus"] as String
            val nodes = s["nodes"] as List<Map<String, Any?>>
            assertTrue("Focus $focus missing in $id", nodes.any { it["id"] == focus })
        }
    }
}
