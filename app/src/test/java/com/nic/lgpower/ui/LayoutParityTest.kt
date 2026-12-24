package com.nic.lgpower.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Prevents Android `ClassCastException` crashes during portrait↔landscape or tablet
 * configuration-change state restoration (`View.onRestoreInstanceState`) caused by two layout
 * variants assigning the same `android:id` to incompatible View classes (e.g., `ScrollView` in
 * `layout/` vs `FrameLayout` in `layout-land/`).
 */
class LayoutParityTest {

    private fun resDir(): File {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
        )
        return candidates.first { it.isDirectory }
    }

    private fun parseViewIds(xmlFile: File): Map<String, String> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val doc = factory.newDocumentBuilder().parse(xmlFile)
        val out = LinkedHashMap<String, String>()
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val rawId = el.getAttributeNS("http://schemas.android.com/apk/res/android", "id")
            if (rawId.isNullOrBlank()) continue
            val cleanId = rawId.removePrefix("@+id/").removePrefix("@id/")
            out[cleanId] = el.tagName
        }
        return out
    }

    @Test
    fun `shared view IDs across portrait and qualified layouts always use identical View classes`() {
        val res = resDir()
        val baseDir = File(res, "layout")
        assertTrue("Missing res/layout directory: ${baseDir.absolutePath}", baseDir.isDirectory)

        val qualifierDirs = res.listFiles { f ->
            f.isDirectory && f.name.startsWith("layout-")
        }.orEmpty().sortedBy { it.name }

        val mismatches = ArrayList<String>()
        for (qualDir in qualifierDirs) {
            val xmlFiles = qualDir.listFiles { f -> f.isFile && f.extension == "xml" }.orEmpty()
            for (qualFile in xmlFiles) {
                val baseFile = File(baseDir, qualFile.name)
                if (!baseFile.isFile) continue
                val baseIds = parseViewIds(baseFile)
                val qualIds = parseViewIds(qualFile)
                for ((id, baseTag) in baseIds) {
                    val qualTag = qualIds[id] ?: continue
                    if (baseTag != qualTag) {
                        mismatches.add(
                            "${qualFile.name} @id/$id: layout/$baseTag != ${qualDir.name}/$qualTag",
                        )
                    }
                }
            }
        }
        assertTrue(
            "Found View class mismatches for shared IDs across layout qualifiers:\n" +
                mismatches.joinToString("\n"),
            mismatches.isEmpty(),
        )
    }
}
