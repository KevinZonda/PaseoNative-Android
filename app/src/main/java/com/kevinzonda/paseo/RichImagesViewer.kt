package com.kevinzonda.paseo

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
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
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt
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
        val image = ImageViewport(viewport, ratio)
        val next = (scale * zoom).coerceIn(1f, image.maxZoom)
        if (next == 1f) return RichZoom()
        val maxX = ((image.width * next - viewport.width) / 2f).coerceAtLeast(0f)
        val maxY = ((image.height * next - viewport.height) / 2f).coerceAtLeast(0f)
        val center = focus - image.center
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
    val route = remember { Conversation(m.active?.uid.orEmpty(), m.workspaceId, m.agentId) }
    var editing by remember { mutableStateOf<RichImageFile?>(null) }
    val context = LocalContext.current
    val reply = route.agent.isNotBlank() && m.page == Page.Chat && m.agentId == route.agent &&
        m.active?.uid == route.host && m.workspaceId == route.workspace
    var chrome by remember(selected) { mutableStateOf(true) }
    MediaPreviewDialog(close) {
        HorizontalPager(pager, Modifier.fillMaxSize()) { index ->
            val tile = tiles[index]
            tile.FetchViewerPage(m)
            key(tile.revision) {
                ZoomableImage(
                    toggle = { chrome = !chrome },
                    onDismiss = close,
                    chromeVisible = chrome && !pager.isScrollInProgress,
                    actions = {
                        val file = tile.file
                        if (file != null && tile.decoded) key(file) { ImageActions(file) }
                    },
                ) { modifier, onRatio ->
                    RichImageContent(
                        tile, true, modifier,
                        onDownload = if (tile.oversized) mediaDownload(m, tile.target) else null,
                        onRatio = onRatio,
                    )
                }
            }
        }
        MediaPreviewHeader(
            selected.title,
            close,
            if (tiles.size > 1) "${pager.currentPage + 1} / ${tiles.size}" else null,
            visible = chrome,
        ) {
            val file = selected.file
            if (reply && file != null && selected.decoded && !pager.isScrollInProgress &&
                file.mime != "image/gif" && file.mime != "image/svg+xml") {
                FloatingAction(I.EditNote, ui("标注后回复"), Modifier.previewPill(), Color.White) {
                    val draft = m.queueDraft(route)
                    val reason = when {
                        m.sending || m.uploading || draft.withdrawing -> ui("正在处理上一条消息")
                        draft.files.size >= FILE_LIMIT -> ui("已达 {0} 个附件上限", FILE_LIMIT)
                        photoBudget(draft.files) <= 0 -> ui("图片总量过大，请减少附件")
                        else -> null
                    }
                    if (reason == null) editing = file
                    else Toast.makeText(context, reason, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    editing?.takeIf { reply }?.let { file ->
        val draft = remember(route) { m.queueDraft(route) }
        PhotoEditor(null, photoBudget(draft.files),
            load = { PhotoSource(file.name, file.mime, file.bytes) }, cancel = { editing = null }) { photo ->
            check(m.page == Page.Chat && m.active?.uid == route.host && m.agentId == route.agent &&
                m.workspaceId == route.workspace && m.queueDraft(route) === draft) { ui("会话已更改，请重新选择") }
            check(!m.sending && !m.uploading) { ui("正在处理上一条消息") }
            draft.attachAnnotation(photo)
            editing = null
            close()
        }
    }
}

// Each page reports its own decoded aspect ratio. Never use a grid thumbnail's load state
// to start handling gestures while the full-size image is still loading or needs consent.
@Composable
internal fun ZoomableImage(
    toggle: () -> Unit,
    onDismiss: (() -> Unit)? = null,
    chromeVisible: Boolean = true,
    actions: (@Composable () -> Unit)? = null,
    content: @Composable (Modifier, (Float) -> Unit) -> Unit,
) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var ratio by remember { mutableFloatStateOf(0f) }
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val controller = remember(viewport, ratio, motion) {
        ImageGestureState(ImageViewport(viewport, ratio), scope, motion)
    }
    val onToggle by rememberUpdatedState(toggle)
    val dismiss = rememberUpdatedState(onDismiss)
    DisposableEffect(controller) { onDispose { controller.stop() } }
    Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged { viewport = it }) {
        // The controls are siblings of the pointer target, so pressing them can't also
        // toggle the chrome, zoom the image, or dismiss the viewer.
        Box(
            Modifier.fillMaxSize()
                .pointerInput(controller) { imageGestures(controller, dismiss) { onToggle() } }
                .semantics {
                    if (controller.image.ready) {
                        onClick(ui("切换工具栏")) { onToggle(); true }
                        customActions = buildList {
                            add(CustomAccessibilityAction(ui("放大")) { controller.step(true); true })
                            add(CustomAccessibilityAction(ui("缩小")) { controller.step(false); true })
                            add(CustomAccessibilityAction(ui("适应屏幕")) { controller.zoomTo(1f); true })
                            if (onDismiss != null)
                                add(CustomAccessibilityAction(ui("关闭图片")) { onDismiss(); true })
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            content(
                Modifier.fillMaxSize().graphicsLayer {
                    val drag = (controller.pull / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
                    scaleX = controller.zoom.scale * (1f - .25f * drag)
                    scaleY = scaleX
                    translationX = controller.zoom.offset.x
                    translationY = controller.zoom.offset.y + controller.pull
                    alpha = 1f - drag
                },
            ) { ratio = it }
        }
        FloatingVisibility(
            visible = chromeVisible && controller.image.ready,
            modifier = Modifier.align(Alignment.BottomCenter)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
                    )
                )
                .padding(bottom = 18.dp),
        ) {
            Row(
                Modifier.floatingMotion(motion)
                    .previewPill()
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val scale = controller.zoom.scale
                val percent = "${(scale * 100).roundToInt()}%"
                ZoomButton(ui("缩小"), scale > 1f, { controller.step(false) }) {
                    Icon(I.ZoomOut, null, Modifier.size(22.dp), Color.White)
                }
                ZoomButton(
                    ui("适应屏幕"), scale > 1f, { controller.zoomTo(1f) },
                    Modifier.widthIn(min = 64.dp, max = 80.dp).semantics { stateDescription = percent },
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(I.FullscreenExit, null, Modifier.size(16.dp), Color.White)
                        Text(percent, color = Color.White, fontSize = 13.sp, maxLines = 1)
                    }
                }
                ZoomButton(ui("放大"), scale < controller.image.maxZoom, { controller.step(true) }) {
                    Icon(I.ZoomIn, null, Modifier.size(22.dp), Color.White)
                }
                actions?.invoke()
            }
        }
    }
}

@Composable
private fun ZoomButton(
    label: String,
    enabled: Boolean,
    press: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { contentDescription = label; role = Role.Button }
            .then(if (enabled) Modifier.tactile(press) else Modifier.clickable(enabled = false) {})
            .graphicsLayer { alpha = if (enabled) 1f else .54f },
        contentAlignment = Alignment.Center,
    ) { content() }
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
    Spacer(Modifier.padding(horizontal = 5.dp).size(1.dp, 21.dp).background(Color.White.copy(.22f)))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Action(I.Download, ui("保存原图"), tint = Color.White) {
            runCatching { save.launch(file.name) }.onFailure { notify(ui("无法打开保存位置")) }
        }
        Action(I.Share, ui("分享原图"), tint = Color.White) {
            runCatching { RichImagesProvider.Share.launch(context, file) }
                .onFailure { notify(ui("无法分享图片")) }
        }
    }
}
