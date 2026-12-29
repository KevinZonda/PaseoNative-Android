package com.kevinzonda.paseo.feature.chat

import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp

// Only the glyphs form the mask. Keep the same RGB at the transparent edges
// so the shoulders of the highlight never pick up a dark fringe.
internal fun Modifier.textSweep(phase: State<Float>, peak: Color, wide: Boolean = false) =
    graphicsLayer { clip = true }
        .drawWithCache {
            if (size.isEmpty()) return@drawWithCache onDrawWithContent { drawContent() }
            val span = size.width
            val width = if (wide) span * .56f else
                (span * .28f).coerceIn(32.dp.toPx(), 120.dp.toPx())
            // A shared clock still advances during the gap. Keep the same display list
            // until the highlight actually intersects this label again.
            val position = derivedStateOf(structuralEqualityPolicy()) {
                val x = if (wide) span * (phase.value * 1.6f - .3f) - width / 2
                    else (span + 2 * width) * phase.value - width
                x.takeIf { it < span && it + width > 0f }
            }
            val edge = peak.copy(alpha = 0f)
            val shoulder = peak.copy(alpha = .28f)
            val brush = Brush.horizontalGradient(
                listOf(edge, shoulder, peak, shoulder, edge), endX = width,
            )
            val band = Size(width, size.height)
            val bounds = Rect(0f, 0f, span, size.height)
            val paint = Paint()
            onDrawWithContent {
                val x = position.value
                if (x == null) {
                    drawContent()
                    return@onDrawWithContent
                }
                // Isolate SrcAtop only for the moving pass. The idle label can be
                // replayed directly without an offscreen surface.
                drawContext.canvas.withSaveLayer(bounds, paint) {
                    drawContent()
                    translate(left = x) {
                        drawRect(brush, size = band, blendMode = BlendMode.SrcAtop)
                    }
                }
            }
        }
        // Only the highlight moves. Retain the glyphs' display list inside the blend mask.
        .graphicsLayer()
