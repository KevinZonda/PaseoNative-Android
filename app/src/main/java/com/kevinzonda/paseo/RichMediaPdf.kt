package com.kevinzonda.paseo

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.CancellationException

internal fun mediaPanLimit(view: Int, content: Float, zoom: Float): Float =
    ((content * zoom - view) / 2f).coerceAtLeast(0f)

@Composable
internal fun RichMediaPdf(bytes: ByteArray, title: String, fail: (String) -> Unit) {
    val app = LocalContext.current.applicationContext
    var page by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var rendered by remember { mutableIntStateOf(-1) }
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var full by remember { mutableStateOf(false) }
    LaunchedEffect(bytes) {
        try {
            readRichPdf(app, bytes, snapshotFlow { page }) { index, count, image ->
                total = count
                rendered = index
                bitmap = image.asImageBitmap()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: IOException) {
            fail(e.message ?: ui("无法打开此 PDF"))
        } catch (_: Exception) {
            fail(ui("无法启动 PDF 阅读器"))
        }
    }
    MediaViewport(title, full, { full = it }) {
        val frame = if (full) Modifier.weight(1f) else Modifier.height(360.dp)
        key(page) {
            var zoom by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            var viewport by remember { mutableStateOf(IntSize.Zero) }
            val image = bitmap?.takeIf { rendered == page }
            fun transform(
                change: Float,
                delta: Offset = Offset.Zero,
                centroid: Offset = Offset.Unspecified,
            ) {
                if (image == null || !change.isFinite()) return
                val fit =
                    minOf(
                        viewport.width.toFloat() / image.width,
                        viewport.height.toFloat() / image.height,
                    )
                val next = (zoom * change).coerceIn(1f, 5f)
                val x = mediaPanLimit(viewport.width, image.width * fit, next)
                val y = mediaPanLimit(viewport.height, image.height * fit, next)
                val pivot =
                    if (centroid.isSpecified)
                        centroid - Offset(viewport.width / 2f, viewport.height / 2f)
                    else Offset.Zero
                val point = pivot + (offset - pivot) * (next / zoom) + delta
                offset = Offset(point.x.coerceIn(-x, x), point.y.coerceIn(-y, y))
                zoom = next
            }
            Box(
                Modifier.fillMaxWidth()
                    .then(frame)
                    .background(muted.copy(alpha = .12f))
                    .clipToBounds()
                    .onSizeChanged {
                        viewport = it
                        offset = Offset.Zero
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (image == null) MediaText(ui("正在渲染第 {0} 页…", page+1), color = muted)
                else {
                    val state = rememberTransformableState { centroid, factor, pan, _ ->
                        transform(factor, pan, centroid)
                    }
                    Image(
                        image,
                        ui("第 {0} 页，共 {1} 页", page+1, total),
                        Modifier.fillMaxSize()
                            .transformable(state, canPan = { zoom > 1f })
                            .pointerInput(image) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (zoom > 1f) {
                                            zoom = 1f
                                            offset = Offset.Zero
                                        } else transform(2f, centroid = it)
                                    }
                                )
                            }
                            .graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                                translationX = offset.x
                                translationY = offset.y
                            },
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                if (page > 0) Action(I.ChevronLeft, ui("上一页")) { page-- }
                else Spacer(Modifier.width(44.dp))
                MediaText(if (total > 0) "${page+1} / $total" else "…")
                if (page + 1 < total) Action(I.ChevronRight, ui("下一页")) { page++ }
                else Spacer(Modifier.width(44.dp))
                Action(I.ZoomOut, ui("缩小")) { transform(.75f) }
                Action(I.ZoomIn, ui("放大")) { transform(1.4f) }
                if (!full) Action(I.Fullscreen, ui("全屏阅读")) { full = true }
            }
        }
    }
}
