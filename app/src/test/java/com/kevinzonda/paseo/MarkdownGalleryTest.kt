package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.media.ImageTile
import com.kevinzonda.paseo.feature.media.RichMarkdownParser
import com.kevinzonda.paseo.feature.media.markdownImagePages
import com.kevinzonda.paseo.feature.media.resolveRichTarget
import org.junit.Assert.*
import org.junit.Test

class MarkdownGalleryTest {
    @Test fun imagesStayInDocumentOrderAcrossParagraphsWithoutGrantingOtherLinks() {
        val source = """
            ![first](https://example.com/a.jpg)

            > ![second](./b.png)

            `![code](./c.png)` [video](./movie.mp4)

            ![again](./b.png)

            ![blocked](../escape.png)

            ![last](/other/private.png)
        """.trimIndent()
        val blocks = RichMarkdownParser().update(source, streaming = false).blocks
        val opened = ImageTile(resolveRichTarget("./b.png", "/repo"), "second", messageId = "message")
        val pages = markdownImagePages(blocks, "/repo", opened)
        assertEquals(3, pages.size)
        assertSame(opened, pages[1])
        assertTrue(pages.all { it.messageId == "message" })
        assertTrue(pages[0].pending)
        assertTrue(pages[2].pending)
        assertFalse(pages[1].pending)
    }
}
