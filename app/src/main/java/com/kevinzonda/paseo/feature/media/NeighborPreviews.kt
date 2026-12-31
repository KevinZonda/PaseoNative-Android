package com.kevinzonda.paseo.feature.media

import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// A pager may compose a page before it enters the viewport. Composition alone
// must never start a remote request, grant consent or decode a full-size bitmap.
internal fun visibleImagePages(current: Int, offset: Float, count: Int): IntRange {
    val first = if (offset < 0f) current - 1 else current
    val last = if (offset > 0f) current + 1 else current
    return first.coerceAtLeast(0)..last.coerceAtMost(count - 1)
}

private fun PagerState.visibleImages() = visibleImagePages(currentPage, currentPageOffsetFraction, pageCount)

@Composable
internal fun isImagePageVisible(pager: PagerState, index: Int): Boolean {
    val visible by remember(pager, index) { derivedStateOf { index in pager.visibleImages() } }
    return visible
}

internal fun RichTarget.canWarmImage(trustedWorkspace: Boolean): Boolean =
    trustedWorkspace && retryableImage && raw.isNotBlank() && path.isNotBlank()

// Keep even a three-page transition below 1/32 of the heap for ARGB previews.
// The settled page still gets the normal zoom-quality decode. No extra Coil LRU.
internal fun neighborSize(width: Int, height: Int, heapBytes: Long): IntSize {
    require(width > 0 && height > 0)
    val pixels = (heapBytes / 32 / 3 / 4).coerceIn(1L, 1_048_576L)
    val edge = maxOf(width, height)
    val scale = minOf(1.0, 3072.0 / edge, sqrt(pixels.toDouble() / width / height))
    return IntSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
}

private val neighborDispatcher = Dispatchers.Default.limitedParallelism(1)

internal fun RichImageFile.decodeNeighbor(): ImageBitmap? {
    if (width <= 0 || height <= 0 || mime == "image/svg+xml") return null
    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, info, _ ->
        val size = neighborSize(info.size.width, info.size.height, Runtime.getRuntime().maxMemory())
        decoder.setTargetSize(size.width, size.height)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }.asImageBitmap()
}

@Composable
internal fun rememberNeighborPreviews(
    m: PaseoModel, tiles: List<ImageTile>, pager: PagerState,
): Map<ImageTile, ImageBitmap> {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val uid = m.active?.uid
    val trusted = lifecycle.isAtLeast(Lifecycle.State.STARTED) && !uid.isNullOrBlank() &&
        m.daemon?.host?.uid == uid && !m.rich.refused && m.hosts.any { it.uid == uid } &&
        m.richCwd.isNotBlank() && m.info.workspaceAllows("workspace.read")
    val visible by remember(pager) { derivedStateOf { pager.visibleImages() } }
    val center = pager.settledPage
    val window = if (trusted && center in visible) (center - 1)..(center + 1) else visible
    val previews = mutableMapOf<ImageTile, ImageBitmap>()
    for (index in window) {
        val tile = tiles.getOrNull(index) ?: continue
        val inView = index in visible
        val eligible = tile.target.canWarmImage(trusted)
        if (!inView && !eligible) continue
        key(tile) {
            // Delay speculation until the user settles. Keep this exact fetch alive
            // when a neighbor becomes visible, even in the middle of a transfer.
            var warm by remember { mutableStateOf<Boolean?>(null) }
            if (inView) {
                if (warm != true) SideEffect { warm = true }
            } else if (tile.missing || tile.error != null) {
                // Dispose a failed speculative read. Retry only on a real visit.
                if (warm != false) SideEffect { warm = false }
            } else if (warm == null && !pager.isScrollInProgress && tiles[center].file != null) {
                LaunchedEffect(Unit) {
                    delay(140)
                    warm = true
                }
            }
            if (inView || warm == true) {
                tile.FetchViewerPage(m)
                val input = tile.input
                var bitmap by remember(input) { mutableStateOf<ImageBitmap?>(null) }
                if (!inView && !pager.isScrollInProgress && input != null && bitmap == null) {
                    LaunchedEffect(input) {
                        bitmap = try {
                            withContext(neighborDispatcher) { input.file.decodeNeighbor() }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // A speculative failure must not replace the normal decoder or retry UI.
                            null
                        }
                    }
                }
                bitmap?.let { previews[tile] = it }
            }
        }
    }
    return previews
}
