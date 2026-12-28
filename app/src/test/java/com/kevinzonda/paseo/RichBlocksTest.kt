package com.kevinzonda.paseo

import androidx.compose.ui.text.style.TextAlign
import com.kevinzonda.paseo.feature.media.*
import dev.snipme.highlights.model.SyntaxLanguage
import org.junit.Assert.*
import org.junit.Test

class RichBlocksTest {
    @Test
    fun aliasesAndUnsupportedLanguages() {
        assertEquals(SyntaxLanguage.KOTLIN, syntaxForBlock(" language-KT title=file"))
        assertEquals(SyntaxLanguage.JAVASCRIPT, syntaxForBlock("js"))
        assertEquals(SyntaxLanguage.CPP, syntaxForBlock("c++"))
        assertNull(syntaxForBlock("moon-script"))
        assertTrue(blockHighlights("const x = 12", "unknown", false).isEmpty())
    }

    @Test
    fun highlighterMarksActualKeywordOffsetsAndUsesTheme() {
        val source = "val item = 2"
        val light = blockHighlights(source, "kotlin", false)
        val dark = blockHighlights(source, "kt", true)
        assertTrue(light.any { source.substring(it.location.start, it.location.end) == "val" })
        assertNotEquals(light, dark)
        assertTrue(blockHighlights("a".repeat(1025), "js", false).isEmpty())
        assertTrue(blockHighlights("x\n".repeat(10000), "js", false).isEmpty())
    }

    @Test
    fun patchHeadersAreNotAdditionsOrRemovals() {
        assertEquals(DiffLine.Meta, diffLine("+++ b/file"))
        assertEquals(DiffLine.Meta, diffLine("--- a/file"))
        assertEquals(DiffLine.Meta, diffLine("@@ -5,12 +7,42 @@"))
        assertEquals(DiffLine.Insert, diffLine("+line"))
        assertEquals(DiffLine.Delete, diffLine("-line"))
        assertEquals(DiffLine.Body, diffLine(" neutral"))
    }

    @Test
    fun rawOffsetsAndEmptyLinesSurviveMixedLineEndings() {
        val lines = BlockLines("a\r\n\r中\nfoo\n")
        assertEquals(listOf("a", "", "中", "foo"), (0 until lines.count).map(lines::text))
        assertEquals(4, lines.start(2))
        assertFalse(lines.more)
        assertEquals("", BlockLines("").text(0))
    }

    @Test
    fun collapsedDocumentDoesNotReadFurtherRows() {
        val lines = BlockLines("first\nsecond\nthird\n", 2)
        assertTrue(lines.more)
        assertEquals(2, lines.count)
        assertEquals("second", lines.text(1))
        assertFalse(BlockLines("1\n2\n", 2).more)
        val all = BlockLines("row\n".repeat(12000))
        assertEquals(12000, all.count)
        assertEquals("row", all.text(11999))
    }

    @Test
    fun largeSingleLinesSplitWithoutBreakingSurrogates() {
        val raw = "x".repeat(1023) + "😺" + "c".repeat(4000)
        val lines = BlockLines(raw + "\nend", splitLong = true)
        assertEquals(1023, lines.text(0).length)
        assertEquals(1, lines.lineNumber(0))
        assertNull(lines.lineNumber(1))
        assertEquals(2, lines.lineNumber(lines.count - 1))
        assertEquals(raw, (0 until lines.count - 1).joinToString("") { lines.text(it) })
        assertEquals(lines.text(0), BlockLines(raw, 1, true).text(0))
    }

    @Test
    fun optionalPipesAndEscapes() {
        assertEquals(listOf("key", "a|b", ""), blockCells(" | key | a\\|b || "))
        assertEquals(listOf("a\\\\", "b"), blockCells("a\\\\|b"))
        assertEquals(listOf("a", "", "b"), blockCells(" a || b "))
        assertEquals(listOf("x|y"), blockCells("x\\|y"))
        assertEquals(listOf("**a**", "[link](url)"), blockCells("**a** | [link](url)"))
    }

    @Test
    fun exactGfmColumnAlignmentAndRaggedRows() {
        val t = BlockTable.parse("left|mid|right|any\n:--|:-:|--:|-\n1|2\n3|4|5|6|7\n")!!
        assertEquals(
            listOf(TextAlign.Left, TextAlign.Center, TextAlign.Right, TextAlign.Start),
            t.columns,
        )
        assertEquals(3, t.rowCount)
        assertEquals(listOf("1", "2", "", ""), t.row(1))
        assertEquals(listOf("3", "4", "5", "6"), t.row(2))
        assertNull(BlockTable.parse("left|right\n---"))
        assertNull(BlockTable.parse("a|b\n-|a"))
        assertNull(BlockTable.parse(""))
    }

    @Test
    fun oversizedTablesCanStillExportWithoutRenderingHugeRows() {
        val wide = "x|".repeat(300) + "\n" + "-|".repeat(300)
        assertNull(BlockTable.parse(wide, forDisplay = true))
        assertEquals(300, BlockTable.parse(wide)!!.columns.size)
        assertNull(BlockTable.parse("x|y\n-|--\n" + "x".repeat(20000) + "|b", forDisplay = true))
        assertEquals(9, BlockLines("abc\n中ab\tc", splitLong = true).widest)
    }

    @Test
    fun exportRawMarkdownCsvAndTsv() {
        val source = "| Name | Info |\r\n| --- | :--: |\r\n|a,b|say \"yes\"|\r\n|中\\|文|x\ty|\r\n"
        assertEquals(source, exportBlockTable(source, BlockCopyFormat.Markdown))
        assertEquals(
            "Name,Info\r\n\"a,b\",\"say \"\"yes\"\"\"\r\n中|文,x\ty",
            exportBlockTable(source, BlockCopyFormat.CSV),
        )
        assertEquals(
            "Name\tInfo\na,b\tsay \"yes\"\n中|文\tx y",
            exportBlockTable(source, BlockCopyFormat.TSV),
        )
        assertEquals(9, blockUnits("中ab\tc"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun pathologicalPaddingIsBounded() {
        val row = "x|".repeat(600)
        exportBlockTable(
            row + "\n" + "-|".repeat(600) + "\n" + "x|\n".repeat(600),
            BlockCopyFormat.CSV,
        )
    }
}
