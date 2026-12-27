package com.kevinzonda.paseo

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import kotlin.math.min
import kotlinx.coroutines.*

internal data class RichZoom(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    fun move(viewport: IntSize, ratio: Float, focus: Offset, zoom: Float, pan: Offset): RichZoom {
        if (
            viewport.width == 0 ||
                viewport.height == 0 ||
                ratio <= 0f ||
                !ratio.isFinite() ||
                !focus.isFinite ||
                !pan.isFinite ||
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
    MediaPreviewDialog(close) {
        HorizontalPager(pager, Modifier.fillMaxSize()) { index ->
            val tile = tiles[index]
            tile.FetchViewerPage(m, index)
            key(tile.revision) {
                ZoomableImage({ chrome = !chrome }) { modifier, onRatio ->
                    RichImageContent(tile, true, modifier, onRatio = onRatio)
                }
            }
        }
        if (chrome) {
            MediaPreviewHeader(
                selected.title,
                close,
                if (tiles.size > 1) "${pager.currentPage + 1} / ${tiles.size}" else null,
            )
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

// Each page reports its own decoded aspect ratio. Never use a grid thumbnail's load state
// to start handling gestures while the full-size image is still loading or needs consent.
@Composable
internal fun ZoomableImage(
    toggle: () -> Unit,
    content: @Composable (Modifier, (Float) -> Unit) -> Unit,
) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var ratio by remember { mutableFloatStateOf(0f) }
    var zoom by remember(viewport) { mutableStateOf(RichZoom()) }
    val onToggle by rememberUpdatedState(toggle)
    Box(
        Modifier.fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .pointerInput(viewport) {
                detectTapGestures(
                    onTap = { onToggle() },
                    onDoubleTap = { focus ->
                        if (ratio > 0f)
                            zoom =
                                if (zoom.scale > 1f) RichZoom()
                                else zoom.move(viewport, ratio, focus, 2.5f, Offset.Zero)
                    },
                )
            }
            .pointerInput(viewport) {
                // A single unzoomed pointer belongs to HorizontalPager. Consume pinches and panning
                // before the pager can start a fling, including the last finger after a pinch.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var pinching = false
                    var dragging = false
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) pinching = true
                        if (zoom.scale > 1f && !dragging)
                            dragging = event.changes.any {
                                (it.position - down.position).getDistance() > viewConfiguration.touchSlop
                            }
                        if (
                            ratio > 0f &&
                                (pinching || dragging) &&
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
        content(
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
        Modifier.previewPill().padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
