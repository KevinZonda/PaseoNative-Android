package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class RichMarkdownTest {
    private fun parse(text: String) = RichMarkdownParser().update(text, false).blocks
    private fun runs(text: String) = (parse(text).single() as MdBlock.Body).runs
    private fun String.plain() = runs(this).joinToString("") { it.text }

    @Test fun initialPlainTextMatchesTheParserAndNeverRevealsMarkup() {
        for (text in listOf("Hi", "Hello world!", "你好，我在看。", "第 2 次")) {
            for (streaming in listOf(true, false)) {
                val page = requireNotNull(initialMarkdownPage(text, streaming, scrolling = false))
                assertEquals(RichMarkdownParser().update(text, streaming), page)
            }
        }
        for (text in listOf("", "    code", "1. list", "**strong**", "a\nb", "a&amp;b",
            "[label](https://private", "www.example.org", "x".repeat(257))) {
            assertNull(initialMarkdownPage(text, streaming = true, scrolling = false))
            assertNull(initialMarkdownPage(text, streaming = true, scrolling = true))
        }
    }

    @Test fun scrollingHistoryRendersSmallFormattedRepliesOnTheFirstFrame() {
        val review = "### Layout review 119\n\n" +
            "Keep **reading position** stable as the window changes. " +
            "多栏布局中，展开侧栏时保持当前段落可见。\n\n" +
            "- Check the `LazyColumn` viewport\n- Verify the floating controls"
        for (text in listOf(review, "See [notes](https://example.org/private)", "a&amp;b", "1. list")) {
            val page = requireNotNull(initialMarkdownPage(text, streaming = false, scrolling = true))
            assertEquals(parse(text), page.blocks)
            assertNull(initialMarkdownPage(text, streaming = false, scrolling = false))
            assertNull(initialMarkdownPage(text, streaming = true, scrolling = true))
        }
    }

    @Test fun onlyOneFormattedMissPerFrameCanUseTheImmediateParser() {
        val cache = TranscriptMarkdownCache()
        fun first(text: String, frame: Long) =
            initialMarkdownPage(text, streaming = false, scrolling = true) { cache.claimImmediateParse(frame) }
        assertNotNull(first("plain", 10))
        assertNull(first("**long**".repeat(100), 10))
        assertNotNull(first("**first**", 10))
        assertNull(first("**another**", 10))
        assertNotNull(first("**another**", 18))
    }

    @Test fun immediateHistoryProjectionBoundsLiteralAndFormattedWorkSeparately() {
        val literal = "你好，世界。".repeat(300)
        assertEquals(parse(literal), initialMarkdownPage(literal, streaming = false, scrolling = true)?.blocks)
        for (text in listOf("x".repeat(2049), "**text**".repeat(33), "a\n".repeat(10), "[x]".repeat(15))) {
            assertNull(initialMarkdownPage(text, streaming = false, scrolling = true))
        }
    }

    @Test fun cumulativeSnapshotsAreIdempotentAndReplacementsResetTheParser() {
        val p = RichMarkdownParser()
        val first = p.update("a\n\nb", true)
        assertSame(first, p.update("a\n\nb", true))
        val next = p.update("a\n\nb\n\nc", true)
        assertSame(first.blocks.first(), next.blocks.first())
        assertEquals(3, next.blocks.size)
        assertEquals(parse("a\n\nnew"), p.update("a\n\nnew", true).blocks)
        assertEquals(parse("x"), p.update("x", true).blocks)
        assertTrue(p.update("", true).blocks.isEmpty())
        assertEquals(parse("x"), p.update("x", false).blocks)
    }

    @Test fun largeStablePrefixKeepsIdentityWhenTailChanges() {
        val p = RichMarkdownParser()
        val prefix = (0 until 300).joinToString("") { "Paragraph $it and **bold**.\n\n" }
        val a = p.update(prefix + "a", true)
        val b = p.update(prefix + "abcd", true)
        assertEquals(301, b.blocks.size)
        assertTrue((b.blocks as TailSnapshot<*>).sharesAllButLast(a.blocks))
        for (i in 0 until 300) assertSame(a.blocks[i], b.blocks[i])
        assertNotEquals(a.blocks.last(), b.blocks.last())
    }

    @Test fun publishedPrefixesSurviveNewBlocksReferenceResolutionAndRetry() {
        val parser = RichMarkdownParser()
        val source = "[see][ref]\n\n## Heading\n\nTail"
        val original = parser.update(source, true)
        val originalBlocks = original.blocks.toList()
        val longer = source + " **bold**\n\nNext"
        val extended = parser.update(longer, true)
        assertSame(original.blocks.first(), extended.blocks.first())
        val settled = longer + "\n\n[ref]: src/file.kt"
        val completed = parser.update(settled, false)
        assertEquals("src/file.kt", (completed.blocks.first() as MdBlock.Body).runs.single().url)
        parser.update("Replacement", true)
        assertEquals(originalBlocks, original.blocks)
        assertEquals(parse(longer), extended.blocks)
        assertEquals(parse(settled), completed.blocks)
    }

    @Test fun partialFenceGetsFinalContentWithoutReinterpretingMarkupInside() {
        val parser = RichMarkdownParser()
        val raw = "```kotlin extra\n  **code**\n\n"
        val open = parser.update(raw, true).blocks.single() as MdBlock.Fence
        assertTrue(open.open)
        assertEquals("kotlin", open.language)
        assertEquals("  **code**\n\n", open.code)
        val closed = parser.update(raw + "```", true).blocks.single() as MdBlock.Fence
        assertFalse(closed.open)
        assertEquals("  **code**\n", closed.code)
        val quote = parse("> ~~~json\n> hello\n> ~~~").single() as MdBlock.Group
        assertEquals(MdBlock.Fence("hello", "json", false), quote.children.single())
        assertEquals(MdBlock.Fence("x\ny", "", false), parse("    x\n    y").single())
    }

    @Test fun characterByCharacterAppendMatchesColdParseAfterFinish() {
        val source = "# 🇨🇳\n\n- [x] step\n  - second\n\n> ok\n\n```js\nx\n```\n\n**end** [here](src/f.kt:8)"
        val p = RichMarkdownParser()
        source.indices.forEach { p.update(source.substring(0, it + 1), true) }
        assertEquals(parse(source), p.update(source, false).blocks)
    }

    @Test fun streamedLiteralsCatchUpOnMarkupDefinitionsAndFinalRendering() {
        val samples = listOf(
            listOf("[see][ref]\n\n你好", "世界！", " plain ".repeat(400), "word", " **bold**", "\n\n[ref]: src/X.kt"),
            listOf("first\n\ntext", " long".repeat(500), " title", "\n---", "\n\n[page](https://example.org)"),
            listOf("first\n\n```kotlin\n", "val value = 2\n".repeat(250), "\n  // text", "\n`", "``", "\n\nend"),
            listOf("~~~sh\n", "echo hi", "\r", "\n", "echo bye", "\n~~~", "\n\n> quote"),
            listOf("   ```js\n", "    quoted", "\n   code", "\n   ```"),
            listOf("hello", " world", " and more", " text"),
            listOf("```json\n", "{", "\n  \"value\": 1", "\n}"),
        )
        for (chunks in samples) {
            val parser = RichMarkdownParser()
            var text = ""
            for (chunk in chunks) {
                text += chunk
                assertEquals(RichMarkdownParser().update(text, true), parser.update(text, true))
            }
            assertEquals(parse(text), parser.update(text, false).blocks)
        }
    }

    @Test fun replacementDiscardsDeferredFenceAndNeverChangesAnEarlierPage() {
        val parser = RichMarkdownParser()
        val prefix = "# Start\n\n```kotlin\n"
        val first = parser.update(prefix, true)
        val second = parser.update(prefix + "abc", true)
        parser.update(prefix + "abcd", true)
        assertSame(first.blocks.first(), second.blocks.first())
        assertEquals(MdBlock.Fence("abc", "kotlin", true), second.blocks.last())
        val replacement = "new [link](file.md)"
        assertEquals(parse(replacement), parser.update(replacement, true).blocks)
    }

    @Test fun nestedListsTasksAndQuotesHaveNativeStructure() {
        val group = parse("> - [x] first\n>   - [ ] second").single() as MdBlock.Group
        assertTrue(group.quote)
        val top = (group.children.single() as MdBlock.Group).children.single() as MdBlock.Group
        assertEquals("☑", top.marker)
        val nested = (top.children.last() as MdBlock.Group).children.single() as MdBlock.Group
        assertEquals("☐", nested.marker)
        assertEquals("7.", ((parse("7. order").first() as MdBlock.Group).children.first() as MdBlock.Group).marker)
    }

    @Test fun paragraphIncludesFormattingAndEscapedEntities() {
        val body = parse("# **strong** *word* ~~old~~ `x`").single() as MdBlock.Body
        assertEquals(1, body.heading)
        assertEquals("strong", body.runs.first { it.bold }.text)
        assertEquals("word", body.runs.first { it.italic }.text)
        assertEquals("old", body.runs.first { it.strike }.text)
        assertEquals("x", body.runs.first { it.code }.text)
        assertEquals("A & B * 🌱", "A &amp; B \\* &#x1F331;".plain())
        assertSame(MdBlock.Rule, parse("---").single())
        assertEquals(2, (parse("Title\n---").single() as MdBlock.Body).heading)
    }

    @Test fun tableStaysIntactAndCellMarkupIsInlineOnly() {
        val source = "| h | value |\n| :- | -: |\n| `x` | a\\|b |"
        assertEquals(MdBlock.Table(source), parse(source).single())
        val cell = mdCell("**Hi** [file](src/app.kt:8) `code`")
        assertTrue(cell.any { it.bold && it.text == "Hi" })
        assertTrue(cell.any { it.code && it.text == "code" })
        assertTrue(cell.any { it.url == "src/app.kt:8" })
        assertTrue(mdPieces(mdCell("![x](v.jpg)"), "", cell = true).single() is MdPiece.Line)
    }

    @Test fun incompleteLinksDontNavigateAndReferencesReprojectAfterDefinition() {
        val parser = RichMarkdownParser()
        val partial = parser.update("[foo](https://unfinished", true).blocks.single() as MdBlock.Body
        assertEquals(listOf(MdRun("foo")), partial.runs)
        parser.update("[click][ref]\n\n", true)
        val done = parser.update("[click][ref]\n\n[ref]: https://example.org", false)
        assertEquals("https://example.org", (done.blocks.single() as MdBlock.Body).runs.single().url)
    }

    @Test fun bracketedWindowsDestinationBecomesClickableOnlyWhenComplete() {
        val root = "C:/Users/Kevin/Desktop/BetterPaseo"
        val label = "打开 HTML 交互 Demo"
        val source = "[$label](<$root/preview/image-send.html>)"
        val parser = RichMarkdownParser()
        val pending = parser.update(source.dropLast(1), true).blocks.single() as MdBlock.Body
        assertEquals(listOf(MdRun(label)), pending.runs)
        val complete = parser.update(source, true).blocks.single() as MdBlock.Body
        assertEquals(complete, parser.update(source, false).blocks.single())
        val (run, target) = (mdPieces(complete.runs, root).single() as MdPiece.Line).parts.single()
        assertEquals(label, run.text)
        assertEquals(RichKind.FILE, target?.kind)
        assertEquals("preview/image-send.html", target?.path)
    }

    @Test fun bracketedUrlsKeepLabelsPreviewsAndSchemeChecks() {
        val url = "https://example.org/page"
        assertEquals(runs("[**site**]($url)"), runs("[**site**](<$url>)"))
        assertEquals(url, runs("[site][id]\n\n[id]: <$url>").single().url)
        val image = mdPieces(runs("![photo](<$url.jpg>)"), "").single() as MdPiece.Preview
        assertEquals(RichKind.IMAGE, image.target.kind)
        val blocked = mdPieces(runs("[no](<javascript:alert>)"), "").single() as MdPiece.Line
        assertEquals("no", blocked.parts.single().first.text)
        assertNull(blocked.parts.single().second)
    }

    @Test fun linksAndLocationsRespectTheSharedResolver() {
        val parts = mdPieces(
            runs("https://example.org `src/F.kt:46` C:\\tmp\\x.kt:3 [go](dir/A.java#L2-L7)"),
            "C:/tmp",
        ).single() as MdPiece.Line
        val targets = parts.parts.mapNotNull { it.second }
        assertEquals(4, targets.size)
        assertEquals(RichKind.WEB, targets[0].kind)
        assertEquals(46, targets[1].lineStart)
        assertEquals(3, targets[2].lineStart)
        assertEquals(7, targets[3].lineEnd)
        val bad = mdPieces(runs("[no](javascript:alert)"), "").single() as MdPiece.Line
        assertNull(bad.parts.single().second)
    }

    @Test fun explicitMediaArePreviewsAndCodeStaysLiteral() {
        val parts = mdPieces(
            runs("![image](a.png) [clip](video.mp4) [voice](a.ogg) [doc](file.pdf) `video.mp4`"),
            "/project",
        )
        assertEquals(
            listOf(RichKind.IMAGE, RichKind.VIDEO, RichKind.AUDIO, RichKind.PDF),
            parts.filterIsInstance<MdPiece.Preview>().map { it.target.kind },
        )
        assertTrue(parts.last() is MdPiece.Line)
    }

    @Test fun formulasSkipCodeAndPrices() {
        val inline = runs("中文\$x^2\$和\\(y\\) `\$z\$`, \$5 and \$10")
        assertEquals(listOf("x^2", "y"), inline.filter { it.math }.map { it.text })
        assertEquals(MdPiece.Formula("a+b"), mdPieces(runs("\\[\na+b\n\\]"), "").single())
        assertEquals(MdPiece.Formula("x"), mdPieces(runs("$$\nx\n$$"), "").single())
        assertTrue(runs("cost \$5 and \$10").none { it.math })
        assertEquals("mermaid", (parse("```mermaid\ngraph LR\n```").single() as MdBlock.Fence).language)
        assertEquals("html", (parse("<div>title</div>").single() as MdBlock.Fence).language)
    }

    @Test fun oneStyledLabelProducesExactlyOnePreview() {
        val piece = mdPieces(runs("[**doc** v2](assets/file.pdf)"), "").single() as MdPiece.Preview
        assertEquals("doc v2", piece.label)
        assertEquals(RichKind.PDF, piece.target.kind)
    }

    @Test fun neverResolveAnUnfinishedAutolinkOrBareLocation() {
        val parser = RichMarkdownParser()
        val first = parser.update("see https://example.org", true).blocks.single() as MdBlock.Body
        assertTrue(first.runs.none { it.url != null })
        val second = parser.update("see https://example.org and src/main.kt", true).blocks.single() as MdBlock.Body
        assertEquals(listOf("https://example.org"), second.runs.mapNotNull { it.url })
        val done = parser.update("see https://example.org and src/main.kt", false).blocks.single() as MdBlock.Body
        assertEquals(listOf("https://example.org", "src/main.kt"), done.runs.mapNotNull { it.url })
    }
}
