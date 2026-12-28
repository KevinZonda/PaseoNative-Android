package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.media.BLOCK_CLIP_LIMIT
import com.kevinzonda.paseo.feature.media.MdBlock
import com.kevinzonda.paseo.feature.media.RichMarkdownParser
import com.kevinzonda.paseo.feature.media.hasCopyableMarkdown
import org.junit.Assert.*
import org.junit.Test

class RichMarkdownCopyTest {
    private fun quote(source: String) =
        RichMarkdownParser().update(source, false).blocks.single() as MdBlock.Group

    @Test fun previewsAreNotProseEvenWithLabelsAndGrouping() {
        for (source in listOf(
            "  \n\t", "---", "![plot](./plot.png)", "![](https://example.org/asset)",
            "[**movie** v2](./movie.mp4) [sound](clip.wav) [doc](file.pdf)",
            "https://example.org/image.jpg", "![photo][id]\n\n[id]: ./pic.png",
            "> ![a](one.jpg)\n> ![b](two.jpg)", "1. ![a](one.png)\n2. [movie](movie.mp4)",
            "```kotlin\n \n```",
        )) assertFalse(source, hasCopyableMarkdown(source))
    }

    @Test fun visibleTextIncludesLiteralCodeAndMixedMedia() {
        for (source in listOf(
            "正文", "![plot](a.png) **caption**", "> [source](app.kt)",
            "`![plot](a.png)`", "```md\n![plot](a.png)\n```", "    ![plot](a.png)",
            "assets/plot.png", "![a](a.png)\n\n## 后记", "| a | b |\n| - | - |",
        )) assertTrue(source, hasCopyableMarkdown(source))
    }

    @Test fun oversizedPayloadDoesNotHideFollowingProse() {
        val payload = "A".repeat(BLOCK_CLIP_LIMIT + 1)
        val image = "![photo](data:image/png;base64,$payload)"
        assertFalse(hasCopyableMarkdown(image))
        assertTrue(hasCopyableMarkdown("$image\n\ncaption"))
        assertTrue(hasCopyableMarkdown(payload))
    }

    @Test fun nestedQuoteCopiesOnlyItsOwnMarkdown() {
        val outer = quote("> **Title**\n>\n> > *a*\n> > b\n>\n>     code")
        assertEquals("**Title**\n\n> *a*\n> b\n\n    code", outer.quoteBody)
        val inner = outer.children.filterIsInstance<MdBlock.Group>().single()
        assertEquals("*a*\nb", inner.quoteBody)
        assertEquals("first\nsecond", quote("> first\nsecond").quoteBody)
        assertNull(quote("> ![photo](p.png)").quoteBody)
    }

    @Test fun alertsHaveNoQuoteCopyAndStreamingQuoteTracksUpdates() {
        val parser = RichMarkdownParser()
        val alert = parser.update("> [!NOTE]\n> hello", false).blocks.single()
        assertNull((alert as? MdBlock.Group)?.quoteBody)
        for (body in listOf("one", "one two", "one two **three**")) {
            val current = parser.update("> $body", true).blocks.single() as MdBlock.Group
            assertEquals(body, current.quoteBody)
        }
    }
}
