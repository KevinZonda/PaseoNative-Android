package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class MarkdownBodyChunksTest {
    private fun MdBlock.run() = (this as MdBlock.Body).runs.single()

    @Test fun ordinaryTextAndRichContentKeepTheirIdentity() {
        val prose = MdRun("x".repeat(4096))
        val original = listOf(
            MdBlock.Body(listOf(MdRun("x".repeat(2048)))),
            MdBlock.Body(listOf(prose), heading = 1),
            MdBlock.Body(listOf(prose.copy(url = "https://example.com"))),
            MdBlock.Body(listOf(prose.copy(math = true))),
            MdBlock.Body(listOf(prose.copy(code = true))),
            MdBlock.Body(listOf(prose, MdRun("styled", italic = true))),
            MdBlock.Fence(prose.text, "kotlin", false),
        )
        val chunks = splitLongMarkdownBodies(original)
        assertSame(original, chunks.blocks)
        original.indices.forEach {
            assertFalse(chunks.isContinuation(it))
            assertEquals(it, chunks.sourceIndex(it))
        }
    }

    @Test fun settledParagraphSplitsAtWordBoundariesWithoutTrimmingText() {
        val text = "Hello world  ".repeat(960).trimEnd()
        val page = RichMarkdownParser().update(text, false)
        val chunks = splitLongMarkdownBodies(page.blocks)
        assertTrue(chunks.blocks.size > 5)
        assertEquals(text, chunks.blocks.joinToString("") { it.run().text })
        chunks.blocks.dropLast(1).forEach { assertTrue(it.run().text.endsWith(" ")) }
    }

    @Test fun continuationAndSourceIndicesRestartAtEachOriginalBlock() {
        val run = MdRun("一段很长的中文。".repeat(1600), bold = true)
        val body = MdBlock.Body(listOf(run))
        val chunks = splitLongMarkdownBodies(listOf(MdBlock.Rule, body, body, MdBlock.Rule))
        val starts = chunks.blocks.indices.filterNot(chunks::isContinuation)
        assertEquals(listOf(0, 1, 2, 3), starts.map(chunks::sourceIndex))
        assertSame(MdBlock.Rule, chunks.blocks.first())
        assertSame(MdBlock.Rule, chunks.blocks.last())
        for (source in 1..2) {
            val parts = chunks.blocks.subList(starts[source], starts[source + 1])
            assertTrue(parts.size > 5)
            assertEquals(run.text, parts.joinToString("") { it.run().text })
            parts.forEachIndexed { index, part ->
                assertEquals(source, chunks.sourceIndex(starts[source] + index))
                assertTrue(part.run().bold)
                assertTrue(part.run().text.length in 1..2048)
                assertTrue(part.run().text.endsWith("。"))
            }
        }
    }

    @Test fun longUnbrokenTextPreservesExtendedGraphemes() {
        for (cluster in listOf("👨‍👩‍👧‍👦", "🇨🇳", "e\u0301", "👍🏽", "a" + "\u0301".repeat(2300))) {
            val text = "x" + cluster.repeat(6400 / cluster.length + 1)
            val chunks = splitLongMarkdownBodies(listOf(MdBlock.Body(listOf(MdRun(text)))))
            assertTrue(chunks.blocks.size > 1)
            assertEquals(text, chunks.blocks.joinToString("") { it.run().text })
            chunks.blocks.forEachIndexed { i, block ->
                val part = if (i == 0) block.run().text.drop(1) else block.run().text
                assertEquals(cluster.repeat(part.length / cluster.length), part)
            }
        }
    }
}
