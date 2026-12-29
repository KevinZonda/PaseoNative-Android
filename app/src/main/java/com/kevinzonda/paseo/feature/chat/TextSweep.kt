package com.kevinzonda.paseo.feature.chat

import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp

// Only the glyphs form the mask. Keep the same RGB at the transparent edges
// so the shoulders of the highlight never pick up a dark fringe.
internal fun Modifier.textSweep(phase: State<Float>, peak: Color, wide: Boolean = false) =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val width = if (wide) size.width * .56f else
                (size.width * .28f).coerceIn(32.dp.toPx(), 120.dp.toPx())
            val edge = peak.copy(alpha = 0f)
            val shoulder = peak.copy(alpha = .28f)
            val brush = Brush.horizontalGradient(
                listOf(edge, shoulder, peak, shoulder, edge), endX = width,
            )
            val band = Size(width, size.height)
            onDrawWithContent {
                drawContent()
                if (width <= 0f) return@onDrawWithContent
                // Preserve the wider compaction pass and the gap between tool passes.
                val x = if (wide) size.width * (phase.value * 1.6f - .3f) - width / 2
                    else (size.width + 2 * width) * phase.value - width
                if (x >= size.width || x + width <= 0f) return@onDrawWithContent
                translate(left = x) {
                    drawRect(brush, size = band, blendMode = BlendMode.SrcAtop)
                }
            }
        }
        // Only the highlight moves. Retain the glyphs' display list inside the blend mask.
        .graphicsLayer()
