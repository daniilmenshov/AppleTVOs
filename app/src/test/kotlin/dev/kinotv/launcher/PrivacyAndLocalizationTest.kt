package dev.kinotv.launcher

import dev.kinotv.launcher.system.PrivacyLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class PrivacyAndLocalizationTest {

    @Test
    fun t30_privacyLogRedactsPinsSecretsUrisAndPaths() {
        val raw = "Pairing pin=4 8 2 6 password=hunter2 token=abc123 file:///storage/emulated/0/DCIM/a.jpg /home/user/private/photo.png"
        val clean = PrivacyLog.sanitize(raw)
        assertFalse("PIN leaked: $clean", clean.contains("4 8 2 6"))
        assertFalse("Password leaked: $clean", clean.contains("hunter2"))
        assertFalse("Token leaked: $clean", clean.contains("abc123"))
        assertFalse("URI leaked: $clean", clean.contains("file://"))
        assertFalse("Path leaked: $clean", clean.contains("/home/user/private"))
        assertTrue(clean.contains("[REDACTED]"))
    }

    @Test
    fun t02_allLocalizationFilesHaveExactKeyParity() {
        val baseDir = locateResDir()
        val defaultStrings = parseStringKeys(File(baseDir, "values/strings.xml"))
        val ruStrings = parseStringKeys(File(baseDir, "values-ru/strings.xml"))
        val deStrings = parseStringKeys(File(baseDir, "values-de/strings.xml"))

        assertTrue("values/strings.xml must not be empty", defaultStrings.size >= 100)
        assertEquals("values vs values-ru mismatch", defaultStrings.keys, ruStrings.keys)
        assertEquals("values vs values-de mismatch", defaultStrings.keys, deStrings.keys)

        for ((k, v) in deStrings) {
            assertFalse("Empty German translation for key=$k", v.isBlank())
        }
        for ((k, v) in ruStrings) {
            assertFalse("Empty Russian translation for key=$k", v.isBlank())
        }
    }

    private fun parseStringKeys(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val list = doc.getElementsByTagName("string")
        val map = LinkedHashMap<String, String>()
        for (i in 0 until list.length) {
            val node = list.item(i)
            val name = node.attributes.getNamedItem("name").nodeValue
            map[name] = node.textContent.orEmpty()
        }
        return map
    }

    private fun locateResDir(): File {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate app/src/main/res from ${File(".").absolutePath}")
    }
}
