package com.kevinzonda.paseo.feature.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.shape.CouiShape
import com.itos.coui.textfield.CouiTextFieldDefaults
import com.itos.coui.textfield.TextField
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.readRichPdf
import com.kevinzonda.paseo.ui
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

internal fun mediaPanLimit(view: Int, content: Float, zoom: Float): Float =
    ((content * zoom - view) / 2f).coerceAtLeast(0f)

internal fun pdfPageIndex(input: String, total: Int): Int? =
    input.toIntOrNull()?.takeIf { it in 1..total }?.minus(1)

// A pinch must never turn into a page swipe when the second finger lifts.
internal fun Modifier.pdfPageSwipe(page: Int, total: Int, fit: Boolean, jump: (Int) -> Unit): Modifier =
    if (!fit || total <= 1) this
    else pointerInput(page, total) {
        val threshold = minOf(64.dp.toPx(), size.width * .2f).coerceAtLeast(viewConfiguration.touchSlop)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var horizontal = false
            while (true) {
                val change = awaitPointerEvent().changes.singleOrNull() ?: break
                if (change.id != down.id) break
                val distance = change.position - down.position
                if (!change.pressed) {
                    if (horizontal && abs(distance.x) >= threshold && abs(distance.x) > abs(distance.y)) {
                        val target = if (distance.x < 0f) page + 1 else page - 1
                        if (target in 0 until total) jump(target)
                    }
                    break
                }
                if (change.isConsumed) break
                if (!horizontal) {
                    if (distance.getDistance() <= viewConfiguration.touchSlop) continue
                    if (abs(distance.y) >= abs(distance.x)) break
                    horizontal = true
                }
                change.consume()
            }
        }
    }

@Composable
internal fun RichMediaPdf(bytes: ByteArray, title: String, fail: (String) -> Unit) {
    val app = LocalContext.current.applicationContext
    var page by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var rendered by remember { mutableIntStateOf(-1) }
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var full by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(bytes, lifecycle) {
        try {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    readRichPdf(app, bytes, snapshotFlow { page }) { index, count, image ->
                        total = count
                        rendered = index
                        bitmap = image.asImageBitmap()
                    }
                } finally {
                    bitmap = null
                }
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
                                .pdfPageSwipe(page, total, zoom == 1f) { page = it }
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
                    jump = { page = it },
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
    jump: (Int) -> Unit,
    zoomBy: (Float) -> Unit,
    reset: () -> Unit,
    fullscreen: () -> Unit,
) {
    val shape = CouiShape(25.dp)
    var choosing by remember { mutableStateOf(false) }
    if (choosing) PdfPageDialog(total, { choosing = false }, jump)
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
            tool(I.ChevronLeft, ui("上一页"), page > 0) { jump(page - 1) }
            if (total > 1) {
                Box(
                    Modifier.heightIn(min = 44.dp).widthIn(min = 48.dp)
                        .semantics { contentDescription = ui("跳转到指定页") }
                        .tactile { choosing = true },
                    contentAlignment = Alignment.Center,
                ) {
                    MediaText("${page + 1} / $total", color = accent)
                }
            } else MediaText(if (total == 1) "1 / 1" else "…")
            tool(I.ChevronRight, ui("下一页"), page + 1 < total) { jump(page + 1) }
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
            (if (total > 999) 140.dp else 110.dp) * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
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

@Composable
internal fun PdfPageDialog(total: Int, dismiss: () -> Unit, jump: (Int) -> Unit) {
    var input by remember { mutableStateOf("") }
    val target = pdfPageIndex(input, total)
    val label = ui("页码（1–{0}）", total)
    com.itos.coui.dialog.Dialog(
        onDismissRequest = dismiss,
        title = ui("跳转到指定页"),
        confirmAction = CouiDialogAction(
            ui("跳转"),
            { if (target != null) { dismiss(); jump(target) } },
            enabled = target != null,
            style = CouiButtonStyle.Primary,
            colors = actionColors(),
        ),
        dismissAction = CouiDialogAction(ui("取消"), dismiss),
    ) {
        val focus = remember { FocusRequester() }
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            TextField(
                value = input,
                onValueChange = { if (it.length <= 10 && it.all(Char::isDigit)) input = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
                    .semantics { contentDescription = label }
                    .clip(CouiShape(18.dp)).background(palette.surfaceVariant),
                maxLines = 1,
                placeholder = label,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 13.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = CouiTextFieldDefaults.colors().copy(text = ink, placeholder = muted, cursor = accent),
            )
            if (input.isNotEmpty() && target == null)
                MediaText(label, Modifier.padding(top = 6.dp), color = palette.error)
        }
        LaunchedEffect(focus) { focus.requestFocus() }
    }
}
