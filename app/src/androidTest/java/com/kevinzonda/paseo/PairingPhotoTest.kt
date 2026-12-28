package com.kevinzonda.paseo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.kevinzonda.paseo.core.network.b64
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.host.PairingQr
import com.kevinzonda.paseo.feature.host.readPairingPhoto
import java.io.File
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Test

// Exercise ImageDecoder and the actual native QR reader on a device, including JPEG loss.
class PairingPhotoTest {
    private fun link(id: String): String {
        val json = """{"v":3,"serverId":"$id","daemonPublicKeyB64":"${ByteArray(32).b64()}","minimumSecurityMode":"protected","relay":{"endpoint":"relay.example:443","useTls":true,"routeId":"rt-${"a".repeat(52)}"}}"""
        return "https://app.paseo.sh/#offer=" +
            Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
    }

    private fun Canvas.code(id: String, corners: FloatArray, inverted: Boolean = false) {
        val bits = QRCodeWriter().encode(link(id), BarcodeFormat.QR_CODE, 900, 900)
        val image = Bitmap.createBitmap(900, 900, Bitmap.Config.ARGB_8888)
        image.setPixels(IntArray(900 * 900) {
            if (bits[it % 900, it / 900] xor inverted) Color.BLACK else Color.WHITE
        }, 0, 900, 0, 0, 900, 900)
        val source = floatArrayOf(0f,0f, 900f,0f, 900f,900f, 0f,900f)
        val transform = Matrix().apply { setPolyToPoly(source, 0, corners, 0, 4) }
        drawBitmap(image, transform, Paint(Paint.FILTER_BITMAP_FLAG))
        image.recycle()
    }

    private fun photo(width: Int, height: Int, draw: Canvas.() -> Unit): PairingQr {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("test-qr", ".jpg", context.cacheDir)
        try {
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(bmp).apply {
                drawColor(Color.DKGRAY)
                val type = Paint().apply { color = Color.LTGRAY; textSize = 36f }
                for (y in 50 until height step 60)
                    drawText("paseo daemon pair --relay   ".repeat(10), 0f, y.toFloat(), type)
                draw()
            }
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 86, it) }
            bmp.recycle()
            return readPairingPhoto(context.contentResolver, Uri.fromFile(file))
        } finally {
            file.delete()
        }
    }

    @Test fun smallCodeInLargePhoto() {
        val result = photo(4032, 3024) {
            code("Small", floatArrayOf(2400f,1450f, 2860f,1490f, 2810f,1950f, 2340f,1900f))
        }
        assertEquals(link("Small"), (result as PairingQr.Match).link)
    }

    @Test fun rotatedInvertedCodeWithPerspective() {
        val result = photo(2400, 1800) {
            code("Tilt", floatArrayOf(1440f,1760f, 1180f,830f, 2110f,590f, 2400f,1490f), true)
        }
        assertEquals(link("Tilt"), (result as PairingQr.Match).link)
    }

    @Test fun twoPairingCodes() {
        val result = photo(1760, 880) {
            code("Studio", floatArrayOf(0f,0f, 880f,0f, 880f,880f, 0f,880f))
            code("Other", floatArrayOf(880f,0f, 1760f,0f, 1760f,880f, 880f,880f))
        }
        assertEquals(PairingQr.Multiple, result)
    }
}
