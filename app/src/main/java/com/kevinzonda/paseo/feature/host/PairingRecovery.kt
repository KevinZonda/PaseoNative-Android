package com.kevinzonda.paseo.feature.host

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import kotlin.math.abs
import kotlin.math.sqrt
import zxingcpp.BarcodeReader

// Confined to the analyzer executor. Keep the normal full-frame YUV scan on every
// attempt, and spend at most one additional pass on a missed frame.
internal class LivePairingReader {
    private val reader = pairingReader(denoise = false)
    private val recovery = pairingReader(denoise = false).apply { options.returnErrors = true }
    private val denoised = pairingReader(denoise = true)
    private val global = pairingReader(denoise = true).apply {
        options.binarizer = BarcodeReader.Binarizer.GLOBAL_HISTOGRAM
    }
    private var buffer: QrLuma? = null
    private var misses = 0
    private var lastSmallCode: Long? = null

    fun read(frame: ImageProxy, onSmallCode: () -> Unit): PairingQr {
        val direct = pairingQr(reader.read(frame).mapNotNull { it.text })
        if (direct != PairingQr.Empty) {
            misses = 0
            lastSmallCode = null
            return direct
        }
        val pass = ++misses % 10
        return when (pass) {
            2 -> pairingQr(denoised.read(frame).mapNotNull { it.text })
            4, 8 -> center(frame).sharpened(recovery, magnify = pass == 8) { small ->
                val now = SystemClock.elapsedRealtime()
                if (small && lastSmallCode?.let { now - it < 2500 } == true) onSmallCode()
                if (small) lastSmallCode = now
            }
            6 -> pairingQr(global.read(frame).mapNotNull { it.text })
            0 -> center(frame).javaScan()
            else -> PairingQr.Empty
        }
    }

    private fun center(frame: ImageProxy): QrLuma {
        val crop = frame.cropRect
        val width = minOf(crop.width(), 1024)
        val height = minOf(crop.height(), 1024)
        val region = buffer?.takeIf { it.width == width && it.height == height }
            ?: QrLuma(width, height).also { buffer = it }
        val plane = frame.planes[0]
        val bytes = plane.buffer.duplicate()
        val start = (crop.top + (crop.height() - height) / 2) * plane.rowStride +
            crop.left + (crop.width() - width) / 2
        for (y in 0 until height) {
            bytes.position(start + y * plane.rowStride)
            bytes.get(region.luma, y * width, width)
        }
        return region
    }
}

// Only downsample for the extra passes, after both full-resolution reads failed.
// Keep the whole photo because the code may be anywhere in a screenshot.
internal fun retryPairingPhoto(image: Bitmap): PairingQr {
    val scale = minOf(1.0, sqrt(2_100_000.0 / image.width / image.height))
    val width = (image.width * scale).toInt().coerceAtLeast(1)
    val height = (image.height * scale).toInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(image, width, height, true)
    val region = QrLuma(width, height)
    try {
        val row = IntArray(width)
        for (y in 0 until height) {
            scaled.getPixels(row, 0, width, 0, y, width, 1)
            for (x in row.indices) {
                val rgb = row[x]
                val green = (rgb shr 8) and 255
                region.luma[y * width + x] =
                    ((((rgb shr 16) and 255) + green * 2 + (rgb and 255)) shr 2).toByte()
            }
        }
    } finally {
        if (scaled !== image) scaled.recycle()
    }
    val result = region.sharpened(pairingReader(denoise = false))
    return if (result == PairingQr.Empty) region.javaScan() else result
}

private class QrLuma(val width: Int, val height: Int) {
    val luma = ByteArray(width * height)
    private val pixels = IntArray(width * height)
    private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val side = minOf(400, width, height)
    private val detail by lazy { Bitmap.createBitmap(side * 2, side * 2, Bitmap.Config.ARGB_8888) }
    private val filter = Paint(Paint.FILTER_BITMAP_FLAG)

    private fun gray(index: Int) = luma[index].toInt() and 255

    // Boost fine edges lost to defocus without averaging across several QR modules.
    // Reuse the last two column sums of the 3x3 unsharp mask as the window slides.
    fun sharpened(
        reader: BarcodeReader,
        magnify: Boolean = false,
        onCandidate: (Boolean) -> Unit = {},
    ): PairingQr {
        if (width < 3 || height < 3) return PairingQr.Empty
        for (y in 0 until height) {
            val above = maxOf(0, y - 1) * width
            val row = y * width
            val below = minOf(height - 1, y + 1) * width
            var mid = gray(above) + gray(row) + gray(below)
            var left = mid
            for (x in 0 until width) {
                val next = minOf(x + 1, width - 1)
                val right = gray(above + next) + gray(row + next) + gray(below + next)
                val value = gray(row + x)
                val sharp = (value + 6 * (value - (left + mid + right) / 9)).coerceIn(0, 255)
                pixels[row + x] = 0xff000000.toInt() or (sharp * 0x010101)
                left = mid
                mid = right
            }
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        // A second sampling scale helps locate dense codes with only a few pixels per module.
        val results = if (magnify) {
            val x = (width - side) / 2
            val y = (height - side) / 2
            Canvas(detail).drawBitmap(bitmap, Rect(x, y, x + side, y + side), Rect(0, 0, side * 2, side * 2), filter)
            // Try a perpendicular scan direction as well (the crop is square).
            reader.read(detail, Rect(), 90)
        } else reader.read(bitmap)
        // A located but unreadable symbol can suggest zoom. Never trust partial text.
        val candidate = results.singleOrNull()?.takeIf { it.error != null }
        onCandidate(candidate != null && centeredSmallCode(candidate.position, magnify))
        return pairingQr(results.mapNotNull { if (it.error == null) it.text else null })
    }

    private fun centeredSmallCode(position: BarcodeReader.Position, magnified: Boolean): Boolean {
        val corners = listOf(position.topLeft, position.topRight, position.bottomLeft, position.bottomRight)
        val short = minOf(width, height) * if (magnified) 2 else 1
        val frameWidth = if (magnified) side * 2 else width
        val frameHeight = if (magnified) side * 2 else height
        val left = corners.minOf { it.x }
        val right = corners.maxOf { it.x }
        val top = corners.minOf { it.y }
        val bottom = corners.maxOf { it.y }
        return maxOf(right - left, bottom - top) < short * 0.42f &&
            abs((left + right - frameWidth) / 2) < short * 0.12f &&
            abs((top + bottom - frameHeight) / 2) < short * 0.12f
    }

    // The independent Java detector is already bundled for QR generation.
    fun javaScan(): PairingQr {
        val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
        return try {
            val image = BinaryBitmap(HybridBinarizer(source))
            val results = QRCodeMultiReader().decodeMultiple(image, mapOf(DecodeHintType.TRY_HARDER to true))
            pairingQr(results.mapNotNull { it.text })
        } catch (_: ReaderException) {
            PairingQr.Empty
        }
    }
}
