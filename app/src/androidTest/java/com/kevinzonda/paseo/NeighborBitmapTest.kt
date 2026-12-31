package com.kevinzonda.paseo

import android.graphics.Bitmap
import android.graphics.Color
import com.kevinzonda.paseo.feature.media.*
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class NeighborBitmapTest {
    @Test fun previewIsBoundedWithoutChangingTheOriginalOrTheZoomDecode() {
        val data = ByteArrayOutputStream()
        val original = Bitmap.createBitmap(2048, 1024, Bitmap.Config.ARGB_8888)
        try {
            original.eraseColor(Color.BLUE)
            assertTrue(original.compress(Bitmap.CompressFormat.PNG, 100, data))
        } finally {
            original.recycle()
        }
        val image = RichData(data.toByteArray(), "image/png", "preview.png").image
        val expected = neighborSize(2048, 1024, Runtime.getRuntime().maxMemory())
        val preview = checkNotNull(image.decodeNeighbor())
        assertEquals(expected.width, preview.width)
        assertEquals(expected.height, preview.height)
        assertEquals(2048, previewDecodeSize(image.width, image.height).width)
        assertArrayEquals(data.toByteArray(), image.bytes)
        assertNull(image.copy(mime = "image/svg+xml").decodeNeighbor())
    }
}
