package com.kevinzonda.paseo

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import com.kevinzonda.paseo.feature.media.BlockLines
import com.kevinzonda.paseo.feature.media.codePreviewText
import org.junit.Assert.*
import org.junit.Test

class CodePreviewTextTest {
    @Test fun hiddenWideLinesOnlyAffectExpandedCode() {
        val lines = BlockLines("短行\n".repeat(14) + "x".repeat(120), splitLong = true)
        assertEquals(4, lines.previewWidest)
        assertEquals(120, lines.widest)
        assertEquals(120, BlockLines("x".repeat(120), splitLong = true).previewWidest)
    }

    @Test fun prefixesMatchIndividualRowsIncludingEmptyAndTrailingLines() {
        for (code in listOf("", "\n", "a\nb", "\na\n\nb\n", "a\n\n", "line\n".repeat(61))) {
            val lines = BlockLines(code, 60, splitLong = true)
            for (shown in 1..lines.count) {
                val expected = (0 until shown).joinToString("\n") { lines.text(it) }
                assertEquals(expected, codePreviewText(lines, shown, null)?.text)
            }
        }
    }

    @Test fun highlightAcrossTheCutIsClippedAtTheLastVisibleCharacter() {
        val code = "a🙂\nb\nhidden"
        val lines = BlockLines(code, splitLong = true)
        val highlighted = buildAnnotatedString {
            append(code)
            addStyle(SpanStyle(color = Color.Red), 1, code.length)
            addStyle(SpanStyle(color = Color.Blue), 6, code.length)
        }
        val visible = checkNotNull(codePreviewText(lines, 2, highlighted))
        assertEquals("a🙂\nb", visible.text)
        val span = visible.spanStyles.single()
        assertEquals(1, span.start)
        assertEquals(visible.length, span.end)
        assertEquals(Color.Red, span.item.color)
    }

    @Test fun syntheticBreaksAndCarriageReturnsKeepTheRowRenderer() {
        for (code in listOf("one\rtwo", "one\r\ntwo", "x".repeat(1025) + "\nlast")) {
            val lines = BlockLines(code, splitLong = true)
            assertNull(codePreviewText(lines, lines.count, null))
        }
    }
}
