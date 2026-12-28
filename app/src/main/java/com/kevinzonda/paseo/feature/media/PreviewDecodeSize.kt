package com.kevinzonda.paseo.feature.media

import androidx.compose.ui.unit.IntSize
import kotlin.math.sqrt

internal const val PREVIEW_MAX_EDGE = 8192
internal const val PREVIEW_MAX_PIXELS = 2400 * 2400

// Spend the same pixel budget as a 2400px square on more lines of a long screenshot.
// Round the long edge down first, then scale both dimensions with integer arithmetic.
internal fun previewDecodeSize(width: Int, height: Int, full: Boolean = true): IntSize {
    require(width > 0 && height > 0)
    val longest = maxOf(width, height)
    val shortest = minOf(width, height)
    val edge = if (full) {
        val byArea = sqrt(PREVIEW_MAX_PIXELS.toDouble() * longest / shortest).toInt()
        minOf(longest, PREVIEW_MAX_EDGE, byArea)
    } else minOf(longest, 200)
    return IntSize(
        (width.toLong() * edge / longest).toInt().coerceAtLeast(1),
        (height.toLong() * edge / longest).toInt().coerceAtLeast(1),
    )
}
