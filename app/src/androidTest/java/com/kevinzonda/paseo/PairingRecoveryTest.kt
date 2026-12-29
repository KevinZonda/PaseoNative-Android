package com.kevinzonda.paseo

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.kevinzonda.paseo.feature.host.LivePairingReader
import com.kevinzonda.paseo.feature.host.PairingQr
import com.kevinzonda.paseo.feature.host.retryPairingPhoto
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class PairingRecoveryTest {
    private val link = "tcp://desk.local:6767?invite=" + "x".repeat(260)

    // Two modules per terminal line, followed by a two-pixel gap in the font.
    @Test fun recoversTerminalRowsFromRotatedCroppedYuv() {
        val bits = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 0, 0)
        val width = bits.width * 9
        val height = (bits.height + 1) * 10
        val frame = yuv(width, height) { x, y ->
            if (y / 10 < bits.height && y % 20 < 18 && bits[x / 9, y / 10]) 12 else 210
        }
        val reader = LivePairingReader()
        repeat(8) {
            val result = reader.read(frame) { fail("Unexpected zoom") }
            if (result is PairingQr.Match) {
                assertEquals(link, result.link)
                return
            }
        }
        fail("Terminal QR was not recovered")
    }

    @Test fun defocusedDenseCodeSurvivesBothRecoveryPaths() {
        val bits = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 0, 0)
        val size = bits.width * 3
        val kernel = intArrayOf(1, 3, 6, 8, 6, 3, 1)
        val gray = IntArray(size * size) { i ->
            var sum = 0
            for (dy in -3..3) for (dx in -3..3) {
                val x = (i % size + dx).coerceIn(0, size - 1) / 3
                val y = (i / size + dy).coerceIn(0, size - 1) / 3
                if (bits[x, y]) sum += kernel[dx + 3] * kernel[dy + 3]
            }
            210 - 198 * sum / (28 * 28)
        }
        val frame = yuv(size, size) { x, y -> gray[y * size + x] }
        val reader = LivePairingReader()
        var result: PairingQr = PairingQr.Empty
        repeat(8) {
            if (result == PairingQr.Empty) result = reader.read(frame) { fail("Unexpected zoom") }
        }
        assertEquals(link, (result as PairingQr.Match).link)
        val photo = Bitmap.createBitmap(
            gray.map { 0xff000000.toInt() or (it * 0x010101) }.toIntArray(), size, size, Bitmap.Config.ARGB_8888
        )
        try {
            assertEquals(link, (retryPairingPhoto(photo) as PairingQr.Match).link)
        } finally {
            photo.recycle()
        }
    }

    @Test fun noZoomOrFalseMatchOnAnEmptyPreview() {
        val frame = yuv(320, 240) { _, _ -> 128 }
        val reader = LivePairingReader()
        repeat(16) { assertSame(PairingQr.Empty, reader.read(frame) { fail("Unexpected zoom") }) }
    }

    @Test fun repeatedSmallDamagedCodeCanSuggestZoomButCannotPair() {
        val bits = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 0, 0)
        val offset = (640 - bits.width * 3) / 2
        val frame = yuv(640, 640) { x, y ->
            val col = (x - offset) / 3
            val row = (y - offset) / 3
            // Obscure enough data to defeat correction while preserving the finder patterns.
            val damaged = x in 279..361 && y in 279..361
            if (!damaged && col in 0 until bits.width && row in 0 until bits.height && bits[col, row]) 12 else 210
        }
        val reader = LivePairingReader()
        var zoom = false
        repeat(14) {
            assertSame(PairingQr.Empty, reader.read(frame) { zoom = true })
            if (it < 7) assertFalse(zoom)
        }
        assertTrue(zoom)
    }

    // Exercise the real native ImageProxy entry point with a nonzero crop and row padding.
    private fun yuv(w: Int, h: Int, gray: (Int, Int) -> Int): ImageProxy {
        val stride = w + 48
        val data = ByteBuffer.allocateDirect(stride * (h + 20))
        for (y in 0 until h) for (x in 0 until w) {
            data.put((y + 10) * stride + x + 8, gray(x, y).toByte())
        }
        val plane = stub<ImageProxy.PlaneProxy> {
            when (it) {
                "getBuffer" -> data
                "getPixelStride" -> 1
                "getRowStride" -> stride
                else -> error(it)
            }
        }
        val info = stub<ImageInfo> { if (it == "getRotationDegrees") 90 else error(it) }
        return stub<ImageProxy> {
            when (it) {
                "getFormat" -> ImageFormat.YUV_420_888
                "getPlanes" -> arrayOf(plane)
                "getCropRect" -> Rect(8, 10, w + 8, h + 10)
                "getImageInfo" -> info
                else -> error(it)
            }
        }
    }

    private inline fun <reified T> stub(crossinline get: (String) -> Any): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> get(method.name) } as T
}
