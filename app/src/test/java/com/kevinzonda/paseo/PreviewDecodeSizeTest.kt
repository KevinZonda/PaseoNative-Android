package com.kevinzonda.paseo

import androidx.compose.ui.unit.IntSize
import com.kevinzonda.paseo.feature.media.previewDecodeSize
import org.junit.Assert.*
import org.junit.Test

class PreviewDecodeSizeTest {
    @Test
    fun longScreenshotsKeepDetailsWithinTheOriginalSquareBudget() {
        assertEquals(IntSize(900, 6000), previewDecodeSize(900, 6000))
        assertEquals(IntSize(6000, 900), previewDecodeSize(6000, 900))
        assertEquals(IntSize(2400, 2400), previewDecodeSize(4800, 4800))
        assertEquals(IntSize(1200, 4800), previewDecodeSize(2160, 8640))
        assertEquals(IntSize(512, 8192), previewDecodeSize(2048, 32768))
    }

    @Test
    fun thumbnailsRemainSmallAndNeverUpscale() {
        assertEquals(IntSize(30, 200), previewDecodeSize(900, 6000, full = false))
        assertEquals(IntSize(200, 1), previewDecodeSize(Int.MAX_VALUE, 1, full = false))
        assertEquals(IntSize(99, 42), previewDecodeSize(99, 42, full = false))
    }

    @Test
    fun extremeDimensionsCannotOverflowOrExceedEitherLimit() {
        val sides = listOf(1, 19, 1080, 2399, 2401, 4096, 8193, 65535, Int.MAX_VALUE)
        for (width in sides) for (height in sides) {
            val result = previewDecodeSize(width, height)
            assertTrue(result.width in 1..minOf(width, 8192))
            assertTrue(result.height in 1..minOf(height, 8192))
            assertTrue(result.width.toLong() * result.height <= 5_760_000)
        }
        assertThrows(IllegalArgumentException::class.java) { previewDecodeSize(0, 1) }
        assertThrows(IllegalArgumentException::class.java) { previewDecodeSize(1, -1) }
    }
}
