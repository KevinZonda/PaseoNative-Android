package com.kevinzonda.paseo

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.itos.coui.shape.CouiShape
import kotlin.math.min
import kotlinx.coroutines.*

internal data class RichZoom(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    fun move(viewport: IntSize, ratio: Float, focus: Offset, zoom: Float, pan: Offset): RichZoom {
        if (
            viewport.width == 0 ||
                viewport.height == 0 ||
                ratio <= 0f ||
                !zoom.isFinite() ||
                zoom <= 0f
        )
            return this
        val next = (scale * zoom).coerceIn(1f, 6f)
        if (next == 1f) return RichZoom()
        val width = viewport.width.toFloat()
        val height = viewport.height.toFloat()
        val maxX = ((min(width, height * ratio) * next - width) / 2f).coerceAtLeast(0f)
        val maxY = ((min(height, width / ratio) * next - height) / 2f).coerceAtLeast(0f)
        val center = focus - Offset(width / 2f, height / 2f)
        val wanted = center + (offset - center) * (next / scale) + pan
        return RichZoom(
            next,
            Offset(wanted.x.coerceIn(-maxX, maxX), wanted.y.coerceIn(-maxY, maxY)),
        )
    }
}

@Composable
internal fun RichImageViewer(m: PaseoModel, tiles: List<ImageTile>, start: Int, close: () -> Unit) {
    val pager = rememberPagerState(initialPage = start, pageCount = { tiles.size })
    val selected = tiles[pager.currentPage]
    var chrome by remember { mutableStateOf(true) }
    Dialog(
        onDismissRequest = close,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { index ->
                val tile = tiles[index]
                tile.FetchViewerPage(m, index)
                ZoomPage(tile) { chrome = !chrome }
            }
            if (chrome) {
                Row(
                    Modifier.align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(.85f), Color.Transparent)
                            )
                        )
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                            )
                        )
                        .padding(8.dp, 6.dp, 8.dp, 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Action(I.Close, ui("关闭"), tint = Color.White, click = close)
                    BasicText(
                        selected.title,
                        Modifier.weight(1f).padding(horizontal = 8.dp),
                        style = TextStyle(color = Color.White, fontSize = 15.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (tiles.size > 1)
                        BasicText(
                            (pager.currentPage + 1).toString() + " / " + tiles.size,
                            Modifier.padding(end = 12.dp),
                            style = TextStyle(color = Color.White, fontSize = 14.sp),
                        )
                }
                val file = selected.file
                if (file != null && selected.decoded && !pager.isScrollInProgress) {
                    Box(
                        Modifier.align(Alignment.BottomCenter)
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(
                                    WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
                                )
                            )
                            .padding(bottom = 18.dp)
                    ) {
                        key(file) { ImageActions(file) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomPage(tile: ImageTile, toggle: () -> Unit) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var ratio by remember { mutableFloatStateOf(1f) }
    var zoom by remember(viewport, tile.revision) { mutableStateOf(RichZoom()) }
    Box(
        Modifier.fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .pointerInput(viewport, tile.revision) {
                detectTapGestures(
                    onTap = { toggle() },
                    onDoubleTap = { focus ->
                        if (tile.decoded)
                            zoom =
                                if (zoom.scale > 1f) RichZoom()
                                else zoom.move(viewport, ratio, focus, 2.5f, Offset.Zero)
                    },
                )
            }
            .pointerInput(viewport, tile.revision) {
                // A single unzoomed pointer belongs to HorizontalPager. Consume pinches and panning
                // before the pager can start a fling, including the last finger after a pinch.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var pinching = false
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) pinching = true
                        if (
                            tile.decoded &&
                                (pinching || zoom.scale > 1f) &&
                                event.changes.any { it.positionChanged() }
                        ) {
                            val focus = event.calculateCentroid(useCurrent = false)
                            if (focus.isSpecified)
                                zoom =
                                    zoom.move(
                                        viewport,
                                        ratio,
                                        focus,
                                        event.calculateZoom(),
                                        event.calculatePan(),
                                    )
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        RichImageContent(
            tile,
            true,
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.offset.x
                translationY = zoom.offset.y
            },
        ) {
            ratio = it
        }
    }
}

@Composable
private fun ImageActions(file: RichImageFile) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun notify(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    val save =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(file.mime)) { uri
            ->
            if (uri != null)
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                                it.write(file.bytes)
                            }
                        }
                        notify(ui("图片已保存"))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        notify(ui("无法保存图片"))
                    }
                }
        }
    Row(
        Modifier.background(Color(0xD5323232), CouiShape(28.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Action(I.Download, ui("保存原图"), tint = Color.White) {
            runCatching { save.launch(file.name) }.onFailure { notify(ui("无法打开保存位置")) }
        }
        Action(I.Share, ui("分享原图"), tint = Color.White) {
            runCatching { RichImagesProvider.Share.launch(context, file) }
                .onFailure { notify(ui("无法分享图片")) }
        }
    }
}
