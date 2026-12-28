package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal const val DefaultStreamFadeMs = 240
internal val streamFadeOptions = listOf(0, 90, 140, DefaultStreamFadeMs)

@Composable
internal fun rememberStreamFade(text: String, duration: Int, newBlock: Boolean): StreamFade? {
    if (duration == 0) return null
    val scope = rememberCoroutineScope()
    return remember(duration) { StreamFade(if (newBlock) "" else text, duration, scope) }
}

/** Keep the full, selectable text in BasicText. Only drawing observes the animation clock. */
internal class StreamFade(
    private var previous: String,
    private val duration: Int,
    private val scope: CoroutineScope,
) {
    private class Batch(val start: Int, val end: Int) {
        val mask = Animatable(.75f)
    }

    private val pending = mutableStateListOf<Batch>()
    private var layout by mutableStateOf<TextLayoutResult?>(null, referentialEqualityPolicy())

    val onLayout: (TextLayoutResult) -> Unit = { result ->
        val text = result.layoutInput.text.text
        // Compare visible text, not Markdown source offsets. A resolved link or a retry
        // may replace the previous run entirely, making old ranges invalid.
        if (!text.startsWith(previous)) {
            pending.clear()
        } else if (text.length > previous.length) {
            val batch = Batch(previous.length, text.length)
            pending.add(batch)
            scope.launch {
                batch.mask.animateTo(0f, tween(duration, easing = LinearOutSlowInEasing))
                pending.remove(batch)
            }
        }
        previous = text
        layout = result
    }

    val modifier = Modifier.drawWithCache {
        val result = layout
        if (result == null || pending.isEmpty()) return@drawWithCache onDrawWithContent { drawContent() }
        // Recompute paths on rewrap, never per frame. Isolate DstOut from the chat background.
        val paths = pending.map { it.mask to result.getPathForRange(it.start, it.end) }
        val bounds = Rect(0f, 0f, size.width, size.height)
        val paint = Paint()
        onDrawWithContent {
            drawContext.canvas.withSaveLayer(bounds, paint) {
                drawContent()
                for ((mask, path) in paths) {
                    drawPath(path, Color.Black, alpha = mask.value, blendMode = BlendMode.DstOut)
                }
            }
        }
    }
}
