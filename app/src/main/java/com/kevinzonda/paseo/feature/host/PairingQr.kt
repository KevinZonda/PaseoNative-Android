package com.kevinzonda.paseo.feature.host

import android.content.ContentResolver
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import com.kevinzonda.paseo.core.network.parseEndpoint
import kotlin.math.sqrt
import zxingcpp.BarcodeReader

// Never put the payload (which can contain credentials) in exceptions or debug strings.
internal sealed interface PairingQr {
    class Match(val link: String) : PairingQr
    data object Empty : PairingQr
    data object Unsupported : PairingQr
    data object Multiple : PairingQr
}

internal fun pairingQr(values: List<String>): PairingQr {
    if (values.isEmpty()) return PairingQr.Empty
    val valid = values.asSequence().map { it.trim() }.distinct().filter { value ->
        // parseEndpoint also accepts arbitrary hostnames and web pages in the manual editor.
        val endpoint = runCatching { parseEndpoint(value) }.getOrNull() ?: return@filter false
        endpoint.relay || value.startsWith("tcp://") ||
            value.startsWith("ws://") || value.startsWith("wss://")
    }.take(2).toList()
    return when (valid.size) {
        0 -> PairingQr.Unsupported
        1 -> PairingQr.Match(valid.single())
        else -> PairingQr.Multiple
    }
}

internal fun pairingReader(denoise: Boolean) = BarcodeReader(
    BarcodeReader.Options(
        formats = setOf(BarcodeReader.Format.QR_CODE),
        tryRotate = true,
        tryHarder = true,
        tryInvert = true,
        tryDownscale = true,
        tryDenoise = denoise,
        textMode = BarcodeReader.TextMode.PLAIN,
        maxNumberOfSymbols = 8,
    )
)

// Preserve small modules in full-resolution phone photos. Bound both pixel count and
// longest edge for panoramas. The native reader also searches at lower resolutions.
internal fun qrPhotoSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val scale = minOf(1.0, 6144.0 / maxOf(width, height), sqrt(12_500_000.0 / width / height))
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}

internal fun readPairingPhoto(resolver: ContentResolver, uri: Uri): PairingQr {
    val reader = pairingReader(denoise = true)
    val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        val (w, h) = qrPhotoSize(info.size.width, info.size.height)
        d.setTargetSize(w, h)
    }
    try {
        fun scan() = pairingQr(reader.read(image).mapNotNull { it.text })
        val first = scan()
        if (first is PairingQr.Match || first == PairingQr.Multiple) return first
        reader.options.binarizer = BarcodeReader.Binarizer.GLOBAL_HISTOGRAM
        val second = scan()
        if (second is PairingQr.Match || second == PairingQr.Multiple) return second
        if (first == PairingQr.Unsupported || second == PairingQr.Unsupported) return PairingQr.Unsupported
        return retryPairingPhoto(image)
    } finally {
        image.recycle()
    }
}
