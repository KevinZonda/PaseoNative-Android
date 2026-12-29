package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.MarkdownLookahead
import com.kevinzonda.paseo.feature.chat.StreamFooter
import com.kevinzonda.paseo.feature.chat.StreamRow
import com.kevinzonda.paseo.feature.chat.adjacentMarkdown
import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class TranscriptMarkdownCacheTest {
    private fun page(text: String) = MdPage(listOf(MdBlock.Body(listOf(MdRun(text)))))

    @Test fun copyAvailabilityIsScopedToExactContentAndTranscript() {
        val cache = TranscriptMarkdownCache()
        val image = "![plot](./plot.png)"
        val captioned = "$image **caption**"
        for (source in listOf(image, captioned, "~~~kt\nval n = 2\n~~~", "---")) {
            assertNull(cache.canCopy(source))
            val page = RichMarkdownParser().update(source, false)
            cache.storeCopyable(source, hasCopyableMarkdown(source, page))
            assertEquals(hasCopyableMarkdown(source), cache.canCopy(source))
        }
        assertEquals(false, cache.canCopy(image))
        assertEquals(true, cache.canCopy(captioned))
        assertNull(TranscriptMarkdownCache().canCopy(image))
        val large = "x".repeat(65537)
        cache.storeCopyable(large, true)
        assertNull(cache.canCopy(large))
    }

    @Test fun longPagesShareAnLruBudgetAndReplacingAPageDoesNotDoubleChargeIt() {
        val cache = TranscriptMarkdownCache()
        val a = "a".repeat(400_000)
        val b = "b".repeat(400_000)
        val c = "c".repeat(400_000)
        val original = page(a)
        cache.store(a, original)
        cache.store(b, page(b))
        cache.store(b, page(b))
        assertSame(original, cache[a])
        cache.store(c, page(c))
        assertNull(cache[b])
        assertSame(original, cache[a])
        assertNotNull(cache[c])
    }

    @Test fun manySmallRunsCountTowardsBudgetAndCannotEvictTheEntireCache() {
        val cache = TranscriptMarkdownCache()
        cache.store("keep", page("keep"))
        val runs = List(40_000) { MdRun("a", bold = it % 2 == 0) }
        val large = "a".repeat(runs.size)
        cache.store(large, MdPage(listOf(MdBlock.Group(listOf(MdBlock.Body(runs))))))
        assertNull(cache[large])
        assertNotNull(cache["keep"])
    }

    @Test fun measurementsAreReusableOnlyUnderMatchingLayoutAndOutlivePageEviction() {
        val cache = TranscriptMarkdownCache()
        val key = MarkdownHeightKey("a".repeat(9_000), 1000, 3f, 1f, 16f)
        cache.store(key.text, page(key.text))
        cache.storeHeight(key, 40_000)
        val blocks = IntArray(160)
        cache.storeBlockHeights(key, blocks)
        blocks[11] = 100
        repeat(48) { cache.store("b$it", page("b$it")) }
        assertNull(cache[key.text])
        assertEquals(40_000, cache.height(key))
        assertEquals(100, cache.blockHeights(key)?.get(11))
        for (other in listOf(
            key.copy(text = "changed"), key.copy(width = 999), key.copy(density = 2f),
            key.copy(fontScale = 1.2f), key.copy(fontSize = 17f),
        )) {
            assertNull(cache.height(other))
            assertNull(cache.blockHeights(other))
        }
        cache.storeBlockHeights(key, IntArray(300_000))
        assertSame(blocks, cache.blockHeights(key))
    }

    @Test fun resizingOneReplyKeepsOtherRepliesAndUsesOnlyRecentExactWidths() {
        val cache = TranscriptMarkdownCache()
        val other = MarkdownHeightKey("other", 900, 2f, 1f, 16f)
        cache.storeHeight(other, 15)
        cache.storeBlockHeights(other, intArrayOf(15))
        val text = "a".repeat(32_000)
        fun key(width: Int) = MarkdownHeightKey(text, width, 2f, 1f, 16f)
        for (width in 900..1100) {
            cache.storeHeight(key(width), width * 2)
            cache.storeBlockHeights(key(width), intArrayOf(width, width))
        }
        assertEquals(15, cache.height(other))
        assertArrayEquals(intArrayOf(15), cache.blockHeights(other))
        assertNull(cache.height(key(1097)))
        assertNull(cache.blockHeights(key(1097)))
        assertEquals(2196, cache.height(key(1098)))
        assertArrayEquals(intArrayOf(1098, 1098), cache.blockHeights(key(1098)))
        cache.storeHeight(key(1101), 50)
        cache.storeBlockHeights(key(1101), intArrayOf(50))
        assertNull(cache.height(key(1099)))
        assertNull(cache.blockHeights(key(1099)))
        assertEquals(2196, cache.height(key(1098)))
        assertNull(cache.blockHeights(key(1100).copy(proseWidth = 1099)))
    }

    private fun row(text: String, type: String = "assistant_message", latest: Boolean = false): StreamRow {
        val entry = Entry("id", json("type" to type, "text" to text), "turn", 1L)
        val footer = if (latest) StreamFooter(entry, "", "", true, null, false, listOf(text)) else null
        return StreamRow(listOf(entry), footer)
    }

    @Test fun prefetchSkipsVisibleStreamingAndNonMarkdownRowsInBothDirections() {
        val rows = listOf(
            row("**new**", latest = true), row("**visible**"), row("visible"),
            row("**prompt**", "user_message"), row("plain"), row("**old**"), row("**large**".repeat(100)),
        )
        assertEquals(listOf("**old**"), adjacentMarkdown(rows, 1, 2, running = true))
        assertEquals(listOf("**old**", "**new**"), adjacentMarkdown(rows, 1, 2, running = false))
        assertEquals(listOf("**old**"), adjacentMarkdown(rows, -2, 2, running = false))
        assertTrue(adjacentMarkdown(rows, 0, rows.size, running = false).isEmpty())
    }

    @Test fun idlePrefetchWarmsShortBurstsOnEitherSideWithoutBatchingLongParses() {
        val long = "**large**".repeat(100)
        val rows = listOf(row("**a**"), row(long), row("**b**"), row("visible")) +
            (1..6).map { row("**$it**") }
        assertEquals(
            listOf("**1**", "**2**", "**3**", "**4**", "**5**", "**b**", "**a**"),
            adjacentMarkdown(rows, 3, 3, running = false),
        )
    }

    @Test fun prefetchExpandsOnFastEdgeCrossingsAndResetsOnReversalOrRest() {
        val ahead = MarkdownLookahead()
        assertEquals(0, ahead.update(0, 4, 0, 0))
        assertEquals(2, ahead.update(0, 4, 1, 10))
        assertEquals(2, ahead.update(1, 5, 1, 300))
        assertEquals(5, ahead.update(2, 6, 1, 340))
        assertEquals(5, ahead.update(3, 6, 1, 350))
        assertEquals(-2, ahead.update(3, 6, -1, 375))
        assertEquals(-5, ahead.update(1, 4, -1, 550))
        assertEquals(-2, ahead.update(0, 3, -1, 800))
        assertEquals(0, ahead.update(0, 3, 0, 810))
    }

    @Test fun prefetchPrioritizesNearestRepliesInDirectionOfTravelAndKeepsOneBehind() {
        val rows = (0..15).map { row("**$it**") }
        assertEquals(
            listOf(9, 10, 11, 12, 13, 5).map { "**$it**" },
            adjacentMarkdown(rows, 6, 8, running = false, ahead = 5),
        )
        assertEquals(
            listOf(5, 4, 3, 2, 1, 9).map { "**$it**" },
            adjacentMarkdown(rows, 6, 8, running = false, ahead = -5),
        )
    }

    @Test fun quickReversalsWarmBothEdgesFirstWithoutGrowingTheQueue() {
        val rows = (0..10).map { row("**$it**") }
        val ahead = MarkdownLookahead()
        fun next(step: Int, ms: Long): List<String> {
            val count = ahead.update(4, 6, step, ms)
            return adjacentMarkdown(rows, 4, 6, running = false, ahead = count, reversing = ahead.reversing)
        }
        assertEquals(listOf("**7**", "**8**", "**3**"), next(1, 10))
        assertEquals(listOf("**3**", "**7**", "**2**"), next(-1, 70))
        next(0, 80)
        assertEquals(listOf("**7**", "**3**", "**8**"), next(1, 110))
        next(0, 260)
        assertEquals(listOf("**3**", "**2**", "**7**"), next(-1, 300))
        assertEquals(listOf("**1**", "**2**"), adjacentMarkdown(
            rows, 0, 0, running = false, ahead = 2, reversing = true,
        ))
    }

    @Test fun prefetchBoundsTotalTextAndSkipsDuplicatesEvenDuringFastScroll() {
        val large = "**a**".repeat(20_000)
        val rows = listOf(
            row("**new**", latest = true), row("visible"), row(large), row("**b**".repeat(18_000)),
            row("**small**"), row("**small**"), row("**last**"),
        )
        assertEquals(
            listOf(large, "**small**", "**last**"),
            adjacentMarkdown(rows, 1, 1, running = true, ahead = 5),
        )
    }
}
