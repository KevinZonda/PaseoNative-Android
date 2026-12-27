package com.kevinzonda.paseo

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.itos.coui.shape.CouiShape
import java.io.IOException
import kotlin.math.roundToInt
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
            val frame = if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(420.dp)
            Column(frame, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.fillMaxWidth()
                        .weight(1f)
                        .background(muted.copy(alpha = .12f))
                        .clipToBounds()
                        .onSizeChanged {
                            viewport = it
                            offset = Offset.Zero
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (image == null) MediaText(ui("正在渲染第 {0} 页…", page + 1), color = muted)
                    else {
                        val state = rememberTransformableState { centroid, factor, pan, _ ->
                            transform(factor, pan, centroid)
                        }
                        Image(
                            image,
                            ui("第 {0} 页，共 {1} 页", page + 1, total),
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
                PdfToolbar(
                    page, total, zoom, image != null, full,
                    previous = { page-- },
                    next = { page++ },
                    zoomBy = { transform(it) },
                    reset = {
                        zoom = 1f
                        offset = Offset.Zero
                    },
                    fullscreen = { full = true },
                )
            }
        }
    }
}

@Composable
private fun PdfToolbar(
    page: Int,
    total: Int,
    zoom: Float,
    ready: Boolean,
    full: Boolean,
    previous: () -> Unit,
    next: () -> Unit,
    zoomBy: (Float) -> Unit,
    reset: () -> Unit,
    fullscreen: () -> Unit,
) {
    val shape = CouiShape(25.dp)
    BoxWithConstraints(
        Modifier.widthIn(max = 390.dp).fillMaxWidth().padding(6.dp)
            .clip(shape).background(palette.surface)
            .border(.7.dp, muted.copy(alpha = .18f), shape)
            .padding(horizontal = 4.dp, vertical = 2.dp)
    ) {
        @Composable
        fun tool(icon: ImageVector, label: String, enabled: Boolean, action: () -> Unit) {
            val size = Modifier.size(42.dp)
            if (enabled) Action(icon, label, size, click = action)
            else Box(size.semantics { disabled() }, contentAlignment = Alignment.Center) {
                Icon(icon, label, Modifier.size(22.dp), tint = muted.copy(alpha = .38f))
            }
        }
        @Composable
        fun pages() {
            tool(I.ChevronLeft, ui("上一页"), page > 0, previous)
            MediaText(if (total > 0) "${page + 1} / $total" else "…")
            tool(I.ChevronRight, ui("下一页"), page + 1 < total, next)
        }
        @Composable
        fun zoomTools() {
            tool(I.ZoomOut, ui("缩小"), ready && zoom > 1f) { zoomBy(.8f) }
            Box(
                Modifier.heightIn(min = 42.dp).widthIn(min = 46.dp)
                    .semantics { contentDescription = ui("重置缩放") }
                    .tactile(reset),
                contentAlignment = Alignment.Center,
            ) {
                MediaText("${(zoom * 100).roundToInt()}%", color = accent)
            }
            tool(I.ZoomIn, ui("放大"), ready && zoom < 5f) { zoomBy(1.25f) }
        }
        val compact = maxWidth < (if (full) 168.dp else 210.dp) +
            (if (total > 999) 140.dp else 110.dp) * androidx.compose.ui.platform.LocalDensity.current.fontScale
        Column {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                pages()
                if (!compact) zoomTools()
                if (!full) tool(I.Fullscreen, ui("全屏阅读"), true, fullscreen)
            }
            if (compact)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    zoomTools()
                }
        }
    }
}
