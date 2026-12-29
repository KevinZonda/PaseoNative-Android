package com.kevinzonda.paseo

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class MarkdownReentryTest {
    @Test fun plainProseKeepsTheOriginalTextOnlyForUnformattedParagraphs() {
        val text = "长段落 English 👩‍💻\n".repeat(100)
        val run = MdRun(text)
        val body = MdBlock.Body(listOf(run))
        assertSame(text, body.plainProse())
        assertNull(body.copy(heading = 1).plainProse())
        assertNull(MdBlock.Body(listOf(run, run)).plainProse())
        for (special in listOf(
            MdRun("  "), run.copy(bold = true), run.copy(italic = true), run.copy(strike = true),
            run.copy(mark = true), run.copy(code = true), run.copy(math = true), run.copy(display = true),
            run.copy(image = true), run.copy(url = "https://example.org"),
        )) assertNull(MdBlock.Body(listOf(special)).plainProse())
    }

    @Test fun singleRunKeepsOriginalTextAndExplicitSizeAcrossScales() {
        val text = "中文和 English 👩‍💻\n".repeat(90)
        for (size in listOf(13.5f, 18f)) {
            val run = MdRun(text, bold = true, mark = true)
            val value = singleMarkdownText(run, size, Color.Black, Color.Blue)
            assertSame(text, value.text)
            val style = SpanStyle(fontSize = size.sp, fontWeight = FontWeight.Bold,
                background = Color.Blue.copy(alpha = .19f))
            assertEquals(buildAnnotatedString { withStyle(style) { append(text) } }, value)
        }
        assertTrue(mdPieces(listOf(MdRun("   ")), "").isEmpty())
        val display = MdRun("x", math = true, display = true)
        assertEquals(MdPiece.Formula("x"), mdPieces(listOf(display), "").single())
    }

    @Test fun formattedCellsReuseOnlyWithinOneWorkspace() {
        val cache = RichBlockCache()
        val source = "[**文档**](/one/file.md)"
        val line = requireNotNull(cache.cell(source, "/one"))
        assertSame(line, cache.cell(source, "/one"))
        assertEquals("file.md", line.parts.single().second?.path)
        val other = requireNotNull(cache.cell(source, "/two"))
        assertEquals(true, other.parts.single().second?.outside)
    }

    @Test fun sampledPreviewRowsAreReusedWithinBudgetAndLaterRowsStillResolve() {
        val source = "h|v\n---|---\n" + "文档|**说明**\n".repeat(12)
        val display = DisplayTable.parse(source)
        val table = requireNotNull(display.table)
        for (index in 0 until table.rowCount) {
            assertEquals(table.row(index), display.row(index))
            if (index < TABLE_PREVIEW) assertSame(display.row(index), display.row(index))
        }
        val wide = DisplayTable.parse("h|v\n---|---\n" + ("a|" + "b".repeat(14000) + "\n").repeat(9))
        assertTrue(wide.previewBytes in 1L..65536L)
        assertEquals(requireNotNull(wide.table).row(5), wide.row(5))
    }
}
