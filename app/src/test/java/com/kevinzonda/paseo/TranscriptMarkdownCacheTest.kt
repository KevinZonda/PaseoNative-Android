package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.StreamFooter
import com.kevinzonda.paseo.feature.chat.StreamRow
import com.kevinzonda.paseo.feature.chat.adjacentMarkdown
import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class TranscriptMarkdownCacheTest {
    private fun page(text: String) = MdPage(listOf(MdBlock.Body(listOf(MdRun(text)))))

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
            row("**prompt**", "user_message"), row("plain"), row("**old**"), row("**too far**"),
        )
        assertEquals(listOf("**old**"), adjacentMarkdown(rows, 1, 2, running = true))
        assertEquals(listOf("**old**", "**new**"), adjacentMarkdown(rows, 1, 2, running = false))
        assertEquals(listOf("**old**"), adjacentMarkdown(rows, -2, 2, running = false))
        assertTrue(adjacentMarkdown(rows, 0, rows.size, running = false).isEmpty())
    }
}
