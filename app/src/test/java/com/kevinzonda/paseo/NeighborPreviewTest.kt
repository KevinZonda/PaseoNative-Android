package com.kevinzonda.paseo

import androidx.compose.ui.unit.IntSize
import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class NeighborPreviewTest {
    @Test fun onlyAuthenticatedWorkspaceImagesMayStartSpeculativeReads() {
        val image = resolveRichTarget("./preview/a.png", "/repo")
        assertTrue(image.canWarmImage(true))
        assertFalse(image.canWarmImage(false))
        for (path in listOf(
            "https://example.org/photo.png", "/outside/p.png", "../outside.png",
            "data:image/png;base64,YQ==", "intent:foo", "./index.html", "clip.mp4",
        )) {
            assertFalse(path, resolveRichTarget(path, "/repo").canWarmImage(true))
        }
        assertFalse(image.copy(raw = "").canWarmImage(true))
        assertFalse(image.copy(kind = RichKind.BLOCKED).canWarmImage(true))
    }

    @Test fun onlyTheVisiblePagesGetTheFullDecoder() {
        assertEquals(1..1, visibleImagePages(1, 0f, 4))
        assertEquals(1..2, visibleImagePages(1, .45f, 4))
        assertEquals(1..2, visibleImagePages(2, -.45f, 4))
        assertEquals(0..0, visibleImagePages(0, -.1f, 4))
        assertEquals(3..3, visibleImagePages(3, .1f, 4))
        assertTrue(visibleImagePages(0, 0f, 0).isEmpty())
    }

    @Test fun warmBitmapsUseASmallFractionOfTheHeapEvenForLongScreenshots() {
        val heap = 128L * 1024 * 1024
        assertEquals(IntSize(64, 48), neighborSize(64, 48, heap))
        for ((w, h) in listOf(8192 to 128, 4096 to 4096, 576 to 16384, 1 to 16384)) {
            val size = neighborSize(w, h, heap)
            assertTrue(size.width in 1..minOf(3072, w))
            assertTrue(size.height in 1..minOf(3072, h))
            assertTrue(size.width.toLong() * size.height * 4 * 3 <= heap / 32)
        }
        assertEquals(IntSize(1024, 1024), neighborSize(4096, 4096, 1024L * 1024 * 1024))
    }
}
