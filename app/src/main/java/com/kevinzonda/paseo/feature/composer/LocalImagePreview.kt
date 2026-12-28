package com.kevinzonda.paseo.feature.composer

import androidx.compose.foundation.Image
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.kevinzonda.paseo.design.Spinner
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.feature.media.PREVIEW_MAX_PIXELS
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

// Keep zoom decodes serial, including across rapid viewer changes. A decode already
// running for the next page should finish once, even if the user lands there mid-read.
private val previewDispatcher = Dispatchers.IO.limitedParallelism(1)

@Composable
internal fun <T : Any> rememberLocalPreviews(
    pages: List<T>,
    pager: PagerState,
    isImage: (T) -> Boolean,
    decode: (T) -> ImageBitmap,
): Map<T, Result<ImageBitmap>> {
    // Scoped to the open viewer and its exact sources (including unsaved edits).
    val cache = remember(pages) { mutableStateMapOf<T, Result<ImageBitmap>>() }
    LaunchedEffect(pages, pager) {
        // In addition to the displayed image, budget at most two ARGB previews.
        val bytesPerPreview = 4L * PREVIEW_MAX_PIXELS
        val spare = Runtime.getRuntime().maxMemory() / 4 / bytesPerPreview
        val slots = 1 + spare.coerceAtMost(2L).toInt()
        var previous = pager.settledPage
        snapshotFlow { pager.settledPage }.conflate().collect { center ->
            val direction = if (center >= previous) 1 else -1
            previous = center
            val wanted = listOf(center, center + direction, center - direction)
                .mapNotNull { pages.getOrNull(it) }.filter(isImage).take(slots)
            cache.entries.removeAll { it.value.isFailure && it.key != pages.getOrNull(center) }
            for (item in wanted) {
                if (pager.settledPage != center) break
                if (item in cache) continue
                if (cache.size >= slots) cache.remove(cache.keys.first { it !in wanted })
                val result = withContext(previewDispatcher) { runCatching { decode(item) } }
                // Retry failed speculative reads when the user actually visits the page.
                if (result.isSuccess || item == pages.getOrNull(center)) cache[item] = result
            }
        }
    }
    return cache
}

@Composable
internal fun LocalImagePreview(
    result: Result<ImageBitmap>?,
    name: String,
    modifier: Modifier,
    onAspect: (Float) -> Unit,
    preview: @Composable (onReady: () -> Unit) -> Unit,
) {
    val image = result?.getOrNull()
    // An offscreen page can lose its cached bitmap without leaving composition.
    // Disable zoom until the new full-size decode is ready.
    SideEffect { onAspect(if (image == null) 0f else image.width.toFloat() / image.height) }
    when {
        image != null -> {
            Image(image, name, modifier, contentScale = ContentScale.Fit)
        }
        result != null -> Text(ui("无法预览此图片"), color = Color.White)
        else -> {
            var ready by remember { mutableStateOf(false) }
            preview { ready = true }
            if (!ready) {
                var slow by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay(400)
                    slow = true
                }
                if (slow) Spinner(color = Color.White)
            }
        }
    }
}
