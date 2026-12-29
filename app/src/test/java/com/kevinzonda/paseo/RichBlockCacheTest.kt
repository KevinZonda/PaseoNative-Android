package com.kevinzonda.paseo

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class RichBlockCacheTest {
    @Test fun columnSamplesPreserveTheRowAndCharacterLimitsAcrossColumnPages() {
        val header = (1..18).joinToString("|") { "h" }
        val source = buildString {
            appendLine(header)
            appendLine(header.replace("h", "---"))
            appendLine((1..18).joinToString("|") { if (it == 18) "宽".repeat(80) else "a" })
            repeat(17) { appendLine("x|y") }
            appendLine("last sampled|x")
            appendLine("excluded but longer|excluded")
        }
        val cache = TranscriptMarkdownCache().richBlocks
        val display = DisplayTable.parse(source)
        cache.storeTable(source, display)
        val cached = checkNotNull(cache.table(source))
        assertSame(display, cached)
        assertEquals(21, checkNotNull(cached.table).rowCount)
        assertEquals(12, cached.columnUnits[0])
        assertEquals(1, cached.columnUnits[1])
        assertEquals(144, cached.columnUnits[17])
        assertNull(cache.table(source + "new|row"))
        assertNull(TranscriptMarkdownCache().richBlocks.table(source))
    }

    @Test fun invalidDisplayTableIsDistinctFromAnUncachedTable() {
        val cache = RichBlockCache()
        val source = "x|y\n---"
        cache.storeTable(source, DisplayTable.parse(source))
        assertNull(checkNotNull(cache.table(source)).table)
    }

    @Test fun tableBudgetIncludesLineOffsets() {
        val cache = RichBlockCache()
        val first = "a\n---\n" + "1\n".repeat(40000)
        val second = "b" + first
        cache.storeTable(first, DisplayTable.parse(first))
        assertNotNull(cache.table(first))
        cache.storeTable(second, DisplayTable.parse(second))
        assertNull(cache.table(first))
        assertNotNull(cache.table(second))
    }

    @Test fun highlightKeysIncludeLanguageSourceAndThemeAndDenseSpansCannotMonopolizeTheBudget() {
        val cache = RichBlockCache()
        val key = HighlightKey("val item = 2", "kt", false)
        val full = AnnotatedString(key.code)
        val text = HighlightedCode(full, full)
        cache.storeHighlight(key, text)
        assertSame(text, cache.highlight(key))
        assertNull(cache.highlight(key.copy(code = "val item = 3")))
        assertNull(cache.highlight(key.copy(language = "js")))
        assertNull(cache.highlight(key.copy(dark = true)))

        val dense = key.copy(code = "x".repeat(4200))
        val annotated = buildAnnotatedString {
            append(dense.code)
            val style = SpanStyle()
            for (i in dense.code.indices) addStyle(style, i, i + 1)
        }
        cache.storeHighlight(dense, HighlightedCode(annotated, null))
        assertNull(cache.highlight(dense))
        assertSame(text, cache.highlight(key))
    }

    @Test fun codePreviewReusesOnlyBoundedOffsetsWithinOneTranscript() {
        val cache = RichBlockCache()
        val source = "value\n".repeat(61)
        val first = cache.codePreview(source)
        assertEquals(60, first.count)
        assertTrue(first.more)
        assertSame(first, cache.codePreview(source.toCharArray().concatToString()))
        assertNotSame(first, RichBlockCache().codePreview(source))
        val large = "x".repeat(65537)
        assertNotSame(cache.codePreview(large), cache.codePreview(large))
    }
}
