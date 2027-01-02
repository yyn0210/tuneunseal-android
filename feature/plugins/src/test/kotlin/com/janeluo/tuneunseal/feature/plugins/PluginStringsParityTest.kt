package com.janeluo.tuneunseal.feature.plugins

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Guards that feature:plugins English and zh-rCN string tables stay in parity. */
class PluginStringsParityTest {

    private fun parse(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val result = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as Element
            result[element.getAttribute("name")] = element.textContent
        }
        return result
    }

    private fun resolveDir(): File {
        var cursor: File? = File("").absoluteFile
        while (cursor != null) {
            for (candidate in listOf("feature/plugins/src/main/res", "src/main/res")) {
                val dir = File(cursor, candidate)
                if (File(dir, "values/strings.xml").exists()) return dir
            }
            cursor = cursor.parentFile
        }
        error("Could not locate feature:plugins resource dir")
    }

    @Test
    fun pluginStrings_matchBetweenEnAndZh() {
        val dir = resolveDir()
        val en = parse(File(dir, "values/strings.xml"))
        val zh = parse(File(dir, "values-zh-rCN/strings.xml"))
        assertTrue("expected a non-empty plugin string table", en.isNotEmpty())
        assertEquals("key sets differ", en.keys, zh.keys)
        val placeholder = Regex("%[0-9]+\\$[sd]|%[sd]")
        for (key in en.keys) {
            assertEquals(
                "placeholder parity mismatch for $key",
                placeholder.findAll(en.getValue(key)).map { it.value }.toList(),
                placeholder.findAll(zh.getValue(key)).map { it.value }.toList(),
            )
        }
    }
}
