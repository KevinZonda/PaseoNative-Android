package com.kevinzonda.paseo

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class RichMediaTest {
    @Test
    fun credentialsAndQueriesAreNeverShownInTheSource() {
        val path = "https://host.example/video.mp4?access_token=private#title"
        val source = richMediaOrigin(RichTarget(path, path, RichKind.VIDEO, external = true))
        assertEquals("外部链接 · host.example", source)
        val malformed = "https://a b/foo?token=secret"
        assertEquals(
            "外部链接",
            richMediaOrigin(RichTarget(malformed, malformed, RichKind.AUDIO, external = true)),
        )
    }

    @Test
    fun marksWorkspaceBoundaryOnHostFiles() {
        val path = "C:/shared/plan.pdf"
        val target = RichTarget(path, path, RichKind.PDF)
        assertEquals("主机文件", richMediaOrigin(target))
        assertEquals("工作区外 · C:/shared/plan.pdf", richMediaOrigin(target.copy(outside = true)))
    }

    @Test
    fun seekBoundsAreSafeForUnknownLengthsAndFastScrubs() {
        assertEquals(0L, mediaSeek(Long.MIN_VALUE, .75f))
        assertEquals(0L, mediaSeek(3000L, -1f))
        assertEquals(0L, mediaSeek(3000L, Float.NaN))
        assertEquals(1501L, mediaSeek(3001L, .5f))
        assertEquals(3000L, mediaSeek(3000L, 1.1f))
        assertEquals(Long.MAX_VALUE, mediaSeek(Long.MAX_VALUE, 1f))
    }

    @Test
    fun playbackClockHandlesUnknownAndLongMedia() {
        assertEquals("0:00", mediaClock(Long.MIN_VALUE))
        assertEquals("0:59", mediaClock(59_999))
        assertEquals("59:59", mediaClock(3_599_999))
        assertEquals("1:00:00", mediaClock(3_600_000))
        assertEquals("25:01:01", mediaClock(90_061_500))
    }

    @Test
    fun rasterLimitsAlsoApplyToUnusualPageShapes() {
        for ((width, height) in
            listOf(
                1 to 1,
                1 to Int.MAX_VALUE,
                Int.MAX_VALUE to 1,
                Int.MAX_VALUE to Int.MAX_VALUE,
                595 to 842,
                842 to 595,
            )) {
            val (w, h) = richPdfSize(width, height)
            assertTrue(w in 1..3072 && h in 1..3072)
            assertTrue(w * h <= 3_000_000)
            if (width == 595 || height == 595)
                assertTrue(abs(w.toDouble() / h - width.toDouble() / height) < .002)
        }
        assertThrows(IllegalArgumentException::class.java) { richPdfSize(0, 1) }
        assertThrows(IllegalArgumentException::class.java) { richPdfSize(1, -1) }
    }

    @Test
    fun unzoomedPagesCannotBeDraggedAway() {
        assertEquals(0f, mediaPanLimit(1000, 900f, 1f), .001f)
        assertEquals(0f, mediaPanLimit(1000, 200f, 2f), .001f)
        assertEquals(400f, mediaPanLimit(1000, 900f, 2f), .001f)
    }
}
