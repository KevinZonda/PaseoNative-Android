package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class MarkdownFilePreviewTest {
    @Test fun windowsAndUnixDocumentsRenderTheSameTable() {
        val document = "# Preview Test\n\n**Bold** [Link](./demo.html)\n\n|A|B|\n|---|---|\n|1|2|\n\n- Entry 000"
        for (newline in listOf("\n", "\r\n", "\r")) {
            val blocks = markdownFileBlocks(document.replace("\n", newline), "README.md")
            assertEquals("line ending length ${newline.length}", 1, blocks.count { it is MdBlock.Table })
        }
    }

    @Test fun markdownNamesAndMimeTypesAreRecognized() {
        assertTrue(isMarkdownDocument("docs/README.MD", "text/plain"))
        assertTrue(isMarkdownDocument("Guide.Markdown"))
        assertTrue(isMarkdownDocument("README", "text/markdown; charset=utf-8"))
        assertTrue(isMarkdownDocument("README", "text/x-markdown"))
        assertFalse(isMarkdownDocument("README.md.txt", "text/plain"))
        assertEquals(RichKind.FILE, resolveRichTarget("README.markdown", "/repo", explicit = false).kind)
    }

    @Test fun linksResolveFromTheDocumentWithoutBypassingHostChecks() {
        fun target(url: String): RichTarget {
            val run = markdownFileRuns(listOf(MdRun("test", url = url)), "docs/%done #1/intro.md").single()
            return resolveRichTarget(requireNotNull(run.url), "/repo")
        }
        assertEquals("docs/%done #1/pic 2.png", target("./pic%202.png").path)
        val file = target("../../src/F.kt#L3-L5")
        assertEquals("src/F.kt", file.path)
        assertEquals(3, file.lineStart)
        assertEquals(5, file.lineEnd)
        assertEquals(RichKind.BLOCKED, target("../../../escape").kind)
        assertEquals(RichKind.BLOCKED, target("javascript:alert(1)").kind)
        assertTrue(target("/other/file.md").outside)
        assertTrue(target("https://example.org/").external)
    }

    @Test fun fileUsesChatBlocksAndResolvesEmbeddedImages() {
        val blocks = markdownFileBlocks(
            "\uFEFF# Heading\n\n![PNG](./fig.png)\n\n| A | B |\n| --- | --- |\n| x | y |\n\n~~~kotlin\nx\n~~~",
            "docs/intro.md",
        )
        assertEquals(1, (blocks.first() as MdBlock.Body).heading)
        assertTrue(blocks.any { it is MdBlock.Table })
        assertTrue(blocks.any { it is MdBlock.Fence })
        val image = blocks.filterIsInstance<MdBlock.Body>()
            .flatMap { mdPieces(it.runs, "/repo") }.filterIsInstance<MdPiece.Preview>().single()
        assertEquals("docs/fig.png", image.target.path)
    }
}
