package com.janeluo.tuneunseal.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * Guards the M2 requirement that English (default) and zh-rCN resources carry
 * the exact same key set, with the same format placeholders in every entry.
 */
class StringResourceParityTest {

    private fun parse(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val result = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as Element
            val name = element.getAttribute("name")
            result[name] = element.textContent
        }
        return result
    }

    private fun checkParity(baseDir: File, enFile: File, zhFile: File) {
        assertTrue("missing $enFile", enFile.exists())
        assertTrue("missing $zhFile", zhFile.exists())
        val en = parse(enFile)
        val zh = parse(zhFile)
        assertTrue("expected a non-empty resource table in $enFile", en.isNotEmpty())
        assertEquals("key sets differ in $baseDir", en.keys, zh.keys)
        val placeholder = Regex("%[0-9]+\\$[sd]|%[sd]")
        for (key in en.keys) {
            assertEquals(
                "placeholder parity mismatch for $key in $baseDir",
                placeholder.findAll(en.getValue(key)).map { it.value }.toList(),
                placeholder.findAll(zh.getValue(key)).map { it.value }.toList(),
            )
        }
    }

    private fun resolveDir(candidates: List<String>): File {
        var cursor: File? = File("").absoluteFile
        while (cursor != null) {
            for (candidate in candidates) {
                val dir = File(cursor, candidate)
                if (File(dir, "values/strings.xml").exists()) return dir
            }
            cursor = cursor.parentFile
        }
        error("Could not locate resource dir among $candidates")
    }

    @Test
    fun designsystemStrings_matchBetweenEnAndZh() {
        val dir = resolveDir(listOf("core/designsystem/src/main/res", "src/main/res"))
        checkParity(
            dir,
            File(dir, "values/strings.xml"),
            File(dir, "values-zh-rCN/strings.xml"),
        )
    }

    @Test
    fun appStrings_matchBetweenEnAndZh() {
        val dir = resolveDir(listOf("app/src/main/res"))
        checkParity(
            dir,
            File(dir, "values/strings.xml"),
            File(dir, "values-zh-rCN/strings.xml"),
        )
    }
}
