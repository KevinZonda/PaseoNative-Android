package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.files.FileReadingPositions
import com.kevinzonda.paseo.feature.files.PanelPosition
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import com.kevinzonda.paseo.feature.files.rowForOffset
import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class MediaRoutingTest {
    @Test
    fun uploadMetadataChangesOnlyTheRenderer() {
        val target = resolveRichTarget("/home/me/.paseo/opaque-id", "/repo")
        for ((mime, kind) in listOf(
            "VIDEO/MP4; codecs=avc1" to RichKind.VIDEO,
            "audio/ogg" to RichKind.AUDIO,
            "image/jpeg" to RichKind.IMAGE,
            "application/pdf; charset=binary" to RichKind.PDF,
        )) {
            val typed = target.withPreviewType(mime, "renamed.txt")
            assertEquals(target.copy(kind = kind), typed)
            assertTrue(typed.outside)
            assertEquals("/home/me/.paseo" to "opaque-id", richHostPath("/repo", typed))
        }
        assertEquals(RichKind.VIDEO, target.withPreviewType("application/octet-stream", "CLIP.MOV").kind)
        assertEquals(RichKind.PDF, target.withPreviewType("", "扫描 件.PdF").kind)
        assertEquals(target, target.withPreviewType("text/plain", "readme.md"))
    }

    @Test
    fun uploadedHostPathsAreLiteralAndStayOutsideUntilConfirmed() {
        val path = "/home/me/.paseo/uploads/id/clip #1 20%25.mp4"
        val target = uploadedFileTarget(path, "/repo", "video/mp4", "clip.mp4")
        assertEquals(path, target.path)
        assertTrue(target.outside)
        assertEquals("/home/me/.paseo/uploads/id" to "clip #1 20%25.mp4", richHostPath("/repo", target))
        val uri = uploadedFileTarget("file:///tmp/a%20b.pdf", "/repo", "", "a b.pdf")
        assertEquals("/tmp/a b.pdf", uri.path)
    }

    @Test
    fun typeHintsDoNotOverrideBlockedExternalOrInlineResources() {
        for (source in listOf("../denied", "content://local/secret", "https://example.org/file",
            "data:image/png;base64,AAAA")) {
            val target = resolveRichTarget(source, "/repo")
            assertEquals(target, target.withPreviewType("video/mp4", "look.mp4"))
        }
    }

    @Test
    fun workspaceRoutesKnownMediaAndKeepsLiteralFileNames() {
        for ((path, kind) in listOf(
            "media/#1 30%25.MP4" to RichKind.VIDEO,
            "audio/节选.M4A" to RichKind.AUDIO,
            "www.example.org/art.webp" to RichKind.IMAGE,
            "notes/a%2Fb.pdf" to RichKind.PDF,
        )) {
            val target = checkNotNull(workspaceMediaTarget(path, "/repo"))
            assertEquals(kind, target.kind)
            assertEquals("/repo" to path, richHostPath("/repo", target))
            assertFalse(target.external || target.outside)
        }
        val target = checkNotNull(workspaceMediaTarget("C:\\repo\\archive\\item", "C:/repo", "audio/aac"))
        assertEquals("archive/item", target.path)
        assertEquals(RichKind.AUDIO, target.kind)
    }

    @Test
    fun workspaceRejectsTraversalAndLeavesPlainTextInTheEditor() {
        for (path in listOf("../outside.pdf", "/tmp/file.mp4", "d/../x.png", "https://site/p.mp4",
            "file://localhost/private.pdf", "x.png#L4", "src/test.kt", "file.txt"))
            assertNull(path, workspaceMediaTarget(path, "/repo"))
        assertNull(workspaceMediaTarget("/tmp/file.mp4", ""))
        assertNull(workspaceMediaTarget("C:/outside/photo.jpg", "C:/repo"))
    }

    @Test
    fun explicitLineAnchorsWinAndReadingPositionsAreIsolated() {
        val store = FileReadingPositions()
        val owner = WorkspaceKey("host-a", "workspace", "/repo")
        val position = PanelPosition(15, 7)
        store.save(owner, "notes.md", position)
        assertEquals(position, store.start(owner, "notes.md", 0, 60))
        assertEquals(PanelPosition(27), store.start(owner, "notes.md", 30, 60))
        assertEquals(PanelPosition(), store.start(owner, "notes.md", 0, 5))
        assertEquals(PanelPosition(), store.start(owner.copy(host = "other"), "notes.md", 0, 60))
        assertEquals(PanelPosition(), store.start(owner.copy(cwd = "/else"), "notes.md", 0, 60))
        assertEquals(PanelPosition(), store.start(owner, "different.md", 0, 60))
    }

    @Test
    fun lineOffsetsAccountForCrLfBlankLinesAndLongRows() {
        val lines = BlockLines("abc\r\n\n" + "x".repeat(3000) + "\ny")
        assertEquals(0, lines.rowForOffset(4))
        assertEquals(1, lines.rowForOffset(5))
        assertEquals(2, lines.rowForOffset(2024))
        assertEquals(3, lines.rowForOffset(3007))
        assertEquals(0, BlockLines("").rowForOffset(0))
    }
}
