package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.files.EditorLineIndex
import com.kevinzonda.paseo.feature.files.rowForOffset
import com.kevinzonda.paseo.feature.media.BlockLines
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class EditorLineIndexTest {
    private fun verify(index: EditorLineIndex) {
        val reference = BlockLines(index.text)
        assertEquals(reference.count, index.count)
        for (offset in 0..index.text.length) {
            val row = reference.rowForOffset(offset)
            assertEquals(row, index.rowForOffset(offset))
            assertEquals(reference.start(row) == offset, index.isStart(offset))
        }
    }

    @Test fun mixedEndingsAndSoftWrapsKeepLogicalOffsets() {
        for (text in listOf("", "\n", "\r\n", "a\rb\n\n", "中".repeat(4095) + "😺\n" + "z".repeat(15000))) {
            verify(EditorLineIndex(text))
        }
    }

    @Test fun changedPageReusesBothSidesWhenOffsetsShift() {
        val text = "line\r\n".repeat(5000)
        val before = EditorLineIndex(text)
        val next = EditorLineIndex(text.replaceRange(6200, 6202, "\r\nreplacement\n"), before)
        assertSame(before.pages.first(), next.pages.first())
        assertSame(before.pages.last().starts, next.pages.last().starts)
        verify(next)
        verify(before)
    }

    @Test fun editsAcrossCrLfAndPageBoundariesMatchFreshIndex() {
        var index = EditorLineIndex(("x".repeat(4095) + "\r\n").repeat(4))
        val random = Random(181)
        repeat(80) {
            val start = if (it == 0) 4095 else random.nextInt(index.text.length + 1)
            val end = (start + if (it == 0) 1 else random.nextInt(100)).coerceAtMost(index.text.length)
            val change = listOf("x", "", "\r", "\n", "\r\n", "多行😺\r\n", "\n".repeat(140)).random(random)
            index = EditorLineIndex(index.text.replaceRange(start, end, change), index)
            verify(index)
        }
        verify(EditorLineIndex("", index))
    }
}
