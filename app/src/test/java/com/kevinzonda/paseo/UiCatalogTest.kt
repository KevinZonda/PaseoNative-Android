package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.values
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test

// Android resources aren't available to local tests. Read the same XML templates and
// exercise the real lookup with the two files intentionally joined by ID, never by order.
private fun strings(folder: String): Map<String, String> {
    val xml = checkNotNull(UiCatalog::class.java.getResourceAsStream("/$folder/strings.xml"))
    val nodes = xml.use {
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).getElementsByTagName("string")
    }
    return buildMap {
        for (i in 0 until nodes.length) {
            val element = nodes.item(i)
            val name = element.attributes.getNamedItem("name").nodeValue
            if (!name.startsWith("ui_")) continue
            val label = element.textContent.removeSurrounding("\"").replace("\\n", "\n")
            check(put(name, label) == null) { "Duplicate resource $name" }
        }
    }
}

private val chinese by lazy { strings("values-zh") }
private val english by lazy { strings("values") }
private val catalog by lazy {
    UiCatalog(chinese.values.toTypedArray(), chinese.keys.map(english::getValue).toTypedArray())
}

internal fun englishText(source: String): String = catalog.englishText(source)

class UiCatalogTest {
    @Test fun allTemplatesHaveUniqueSourcesAndMatchingSlots() {
        assertEquals(english.keys, chinese.keys)
        assertEquals(chinese.size, chinese.values.toSet().size)
        fun slots(text: String) = Regex("""\{\d+\}""").findAll(text).map { it.value }.sorted().toList()
        for ((key, text) in chinese) assertEquals(key, slots(text), slots(english.getValue(key)))
    }

    @Test fun retainWhitespaceAndEscapeSequences() {
        assertEquals(", ", englishText("，"))
        assertEquals("  New chat", englishText("  新建会话"))
        assertEquals("Host public key fingerprint (SHA-256)\n{0}", englishText("主机公钥指纹（SHA-256）\n{0}"))
    }
}
