package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class StreamingMarkdownLayoutTest {
    private val live = MarkdownHeightKey("", 300, 1f, 1f, 16f)
    private fun body(text: String) = MdBlock.Body(listOf(MdRun(text)))
    private fun layout(chunks: MarkdownBodyChunks) = BlockLayout(live, chunks, 5, 20f, 50, null)

    @Test fun changingOnlyTheTailSkipsAllEarlierBlocksAndRetainsMeasuredHeights() {
        val prefix = object : AbstractList<MdBlock>() {
            var reads = 0
            override val size = 4_000
            override fun get(index: Int): MdBlock {
                reads++
                return MdBlock.Rule
            }
        }
        val first = splitLongMarkdownBodies(TailSnapshot(prefix, listOf(body("A"))))
        val page = layout(first)
        page.measure(100, 73)
        page.update(100)
        val original = page.offsets
        val before = original.last()
        prefix.reads = 0
        val next = splitLongMarkdownBodies(TailSnapshot(prefix, listOf(body("A\nB"))), first)
        assertEquals(prefix.size, page.refresh(next, live, null))
        assertSame(original, page.offsets)
        assertEquals(before + 20, page.offsets.last())
        assertEquals(78, page.offsets[101] - page.offsets[100])
        assertEquals(0, prefix.reads)
    }

    @Test fun appendingASingleParagraphKeepsCompletedPiecesAndOriginalAnchors() {
        val original = "中".repeat(2050)
        val first = splitLongMarkdownBodies(listOf(body(original)))
        val page = layout(first)
        page.measure(0, 610)
        page.update(0)
        val next = splitLongMarkdownBodies(listOf(body(original + "文".repeat(1800)), body("tail")), first)
        assertSame(first.blocks.first(), next.blocks.first())
        assertEquals(1, page.refresh(next, live, null))
        assertEquals(610, page.offsets[1])
        assertEquals(listOf(0, 0, 0, 1), next.blocks.indices.map(next::sourceIndex))
        page.measure(1, 17)
        page.measure(2, 17)
        page.update(1)
        assertArrayEquals(intArrayOf(0, 610, 627, 649, 669), page.offsets)
    }

    @Test fun correctionsAndRetriesDiscardStaleMetricsWithoutMutatingFinishedReplies() {
        val cache = TranscriptMarkdownCache()
        val first = splitLongMarkdownBodies(List(100) { body("row $it") })
        val page = layout(first)
        page.mounted = 60..90
        page.measure(0, 42)
        page.update(0)
        val done = live.copy(text = "complete")
        page.refresh(first, done, cache)
        assertEquals(42, cache.blockHeights(done)!![0])
        val changed = splitLongMarkdownBodies(List(100) { body("changed $it") })
        assertEquals(0, page.refresh(changed, live, null))
        assertArrayEquals(layout(changed).offsets, page.offsets)
        assertEquals(42, cache.blockHeights(done)!![0])
        val shorter = splitLongMarkdownBodies(listOf(body("only one")))
        page.refresh(shorter, live, null)
        assertTrue(page.mounted.isEmpty())
        assertArrayEquals(intArrayOf(0, 20), page.offsets)
    }
}
