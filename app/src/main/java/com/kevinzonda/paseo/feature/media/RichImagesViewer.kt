package com.kevinzonda.paseo.feature.media

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.Page
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.FILE_LIMIT
import com.kevinzonda.paseo.feature.composer.PhotoEditor
import com.kevinzonda.paseo.feature.composer.PhotoSource
import com.kevinzonda.paseo.feature.composer.photoBudget
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import kotlin.math.roundToInt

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
internal fun RichImageViewer(m: PaseoModel, viewer: ImageViewerSession, close: () -> Unit) {
    var tiles by remember(viewer) { mutableStateOf(viewer.pages) }
    val pager = remember(tiles) {
        PagerState(currentPage = tiles.indexOf(viewer.selected).coerceAtLeast(0), pageCount = { tiles.size })
    }
    val selected = tiles[pager.currentPage]
    val expanded = viewer.pages
    val ready = tiles !== expanded && !pager.isScrollInProgress
    SideEffect {
        viewer.selected = selected
        // Additional pages can appear on either side. Wait for an active swipe to finish.
        if (ready) tiles = expanded
    }
    val route = viewer.route
    var editing by remember { mutableStateOf<RichImageFile?>(null) }
    val context = LocalContext.current
    val reply = route.agent.isNotBlank() && m.page == Page.Chat && m.agentId == route.agent &&
        m.active?.uid == route.host && m.workspaceId == route.workspace
    var chrome by remember(selected) { mutableStateOf(true) }
    MediaPreviewDialog(close) {
        val neighbors = rememberNeighborPreviews(m, tiles, pager)
        HorizontalPager(pager, Modifier.fillMaxSize()) { index ->
            if (!isImagePageVisible(pager, index)) {
                Box(Modifier.fillMaxSize())
                return@HorizontalPager
            }
            val tile = tiles[index]
            val menu = key(tile) { imageMenu(tile, m) }
            key(tile, tile.revision) {
                ZoomableImage(
                    toggle = { chrome = !chrome },
                    position = viewer.position(tile),
                    pager = pager,
                    onMenu = menu.open,
                    onDismiss = close,
                    chromeVisible = chrome && !pager.isScrollInProgress,
                    actions = {
                        val file = tile.file
                        if (file != null && tile.decoded) ImageActions(menu)
                    },
                ) { modifier, onRatio ->
                    RichImageContent(
                        tile, true, modifier,
                        onMenu = menu.open,
                        onOversized = tile.oversizedAction(m, close),
                        preview = neighbors[tile],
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
    pager: PagerState? = null,
    onDismiss: (() -> Unit)? = null,
    chromeVisible: Boolean = true,
    onMenu: (() -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    position: ImagePosition? = null,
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
    val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
    val dismiss = rememberUpdatedState(onDismiss)
    val menu = rememberUpdatedState(onMenu)
    val location = position ?: remember { ImagePosition() }
    DisposableEffect(controller, location) {
        location.restore(controller)
        onDispose {
            location.save(controller)
            controller.stop()
        }
    }
    Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged { viewport = it }) {
        // The controls are siblings of the pointer target, so pressing them can't also
        // toggle the chrome, zoom the image, or dismiss the viewer.
        Box(
            Modifier.fillMaxSize()
                .pointerInput(controller, pager, direction) {
                    imageGestures(controller, dismiss, menu, pager, direction) { onToggle() }
                }
                .semantics {
                    if (controller.image.ready) {
                        onClick(ui("切换工具栏")) { onToggle(); true }
                        if (onMenu != null) onLongClick(ui("图片操作")) { onMenu(); true }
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
                    // Use the existing layer and the finger's position. No extra clock or crossfade.
                    val turning = if (motion && pager != null)
                        kotlin.math.abs(pager.currentPageOffsetFraction) else 0f
                    scaleX = controller.zoom.scale * (1f - .25f * drag) * (1f - .052f * turning)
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
            ZoomControls(controller, motion, actions, trailing)
        }
    }
}

@Composable
private fun ZoomControls(
    controller: ImageGestureState,
    motion: Boolean,
    actions: (@Composable () -> Unit)?,
    trailing: (@Composable () -> Unit)?,
) {
    Layout(
        modifier = if (trailing == null) Modifier else Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        content = {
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
            if (trailing != null) Box { trailing() }
        },
    ) { children, bounds ->
        val free = bounds.copy(minWidth = 0, minHeight = 0)
        val zoom = children.first().measure(free)
        val end = children.getOrNull(1)?.measure(free)
        val width = if (end == null) zoom.width else bounds.maxWidth
        val gap = 8.dp.roundToPx()
        val center = (width - zoom.width) / 2
        // Shift the zoom controls only as far as necessary. Stack on narrow screens.
        val room = width - zoom.width - (end?.width ?: 0) - gap
        val stack = end != null && room < 0
        val endHeight = end?.height ?: 0
        val height = if (stack) zoom.height + gap + endHeight else maxOf(zoom.height, endHeight)
        layout(width, height) {
            zoom.placeRelative(if (end == null || stack) center else minOf(center, room),
                if (stack) 0 else (height - zoom.height) / 2)
            end?.placeRelative(width - end.width, if (stack) height - end.height else (height - end.height) / 2)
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
private fun ImageActions(menu: ImageMenu) {
    Spacer(Modifier.padding(horizontal = 5.dp).size(1.dp, 21.dp).background(Color.White.copy(.22f)))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Action(I.Download, ui("保存到相册"), tint = Color.White, click = menu.saveToGallery)
        Action(I.Share, ui("分享原图"), tint = Color.White, click = menu.share)
    }
}
