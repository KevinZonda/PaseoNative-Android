package com.kevinzonda.paseo.feature.composer

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil3.ImageLoader
import com.itos.coui.backdrop.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.navigation.islandMotion
import com.kevinzonda.paseo.ui
import java.util.Locale

private fun Modifier.inactivePickerAction() =
    alpha(.4f).semantics(mergeDescendants = true) { disabled() }

@Composable
private fun Modifier.pickerAction(enabled: Boolean, action: () -> Unit) =
    if (enabled) tactile(action) else inactivePickerAction()

@Composable
internal fun AttachmentGrid(
    list: LazyListState,
    items: List<GalleryItem>,
    access: GalleryAccess,
    loading: Boolean,
    failed: Boolean,
    retry: () -> Unit,
    loader: ImageLoader,
    selected: List<String>,
    expanded: Boolean,
    changeSize: () -> Unit,
    modifier: Modifier,
    backdrop: CouiBackdrop,
    close: () -> Unit,
    preview: (String) -> Unit,
    toggle: (String) -> Unit,
    authorize: () -> Unit,
    system: () -> Unit,
    shoot: () -> Unit,
    files: () -> Unit,
    selectedInfo: List<GalleryItem>,
    glass: Int,
    notice: String?,
    working: Boolean,
    recoverable: List<GalleryItem> = emptyList(),
    confirm: () -> Unit,
) {
    val granted = access != GalleryAccess.None
    val subtitle =
        when (access) {
            GalleryAccess.None -> null
            GalleryAccess.Selected -> ui("本机最近添加（部分授权）")
            GalleryAccess.Photos -> ui("本机最近添加（仅照片）")
            GalleryAccess.Videos -> ui("本机最近添加（仅视频）")
            GalleryAccess.Full -> ui("本机最近添加")
        }
    // A moving sheet crosses many heights during a drag. Keep its controls stable until resize.
    val compact =
        LocalWindowInfo.current.containerSize.height <= with(LocalDensity.current) { 420.dp.roundToPx() }
    val gap = 2.dp
    val radius = 17.dp
    val motion = LocalMotion.current
    val hasSelection = selected.isNotEmpty()
    val gallery = if (recoverable.isEmpty()) items else recoverable + items
    @Composable
    fun cell(position: Int, modifier: Modifier) {
        val item = gallery.getOrNull(position)
        if (item == null) Spacer(modifier)
        else
            key(item.uri) {
                GalleryCell(item, loader, modifier, selected.indexOf(item.uri) + 1, !working, preview, toggle)
            }
    }
    val capture = canRenderGlass(glass)
    val window = if (capture) com.itos.coui.menu.rememberCouiWindowBackdrop() else null
    GalleryLayout(backdrop, capture, content = { footer, body ->
        Column(Modifier.fillMaxSize().then(body)) {
            Box(Modifier.fillMaxWidth().then(modifier)) {
                // Extend only the header material behind the gallery corners. Keep its bottom
                // border under the opaque list without moving the controls or their drag area.
                Box(
                    Modifier.matchParentSize().layout { measurable, bounds ->
                        val extra = (radius + gap).roundToPx()
                        val layer = measurable.measure(bounds.offset(vertical = extra))
                        layout(bounds.maxWidth, bounds.maxHeight) { layer.place(0, 0) }
                    }.glassOrSolid(window, 0.dp, glass)
                )
                Row(
                    Modifier.fillMaxWidth().padding(
                        start = 16.dp, top = if (compact) 14.dp else 18.dp,
                        end = 16.dp, bottom = if (compact) 2.dp else 8.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FloatingAction(I.Close, ui("关闭附件"), Modifier.size(40.dp)
                        .background(palette.surface.copy(.85f), CircleShape), click = close)
                    Column(
                        Modifier.weight(1f).heightIn(min = if (compact) 42.dp else 48.dp)
                            .pickerAction(!working, system)
                            .semantics { if (!working) onClick(label = ui("系统相册"), action = null) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (granted) ui("最近项目") else ui("系统相册"),
                                Modifier.weight(1f, fill = false), fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(I.ExpandMore, null, Modifier.size(19.dp))
                        }
                        if (subtitle != null)
                            Text(subtitle, color = muted, fontSize = 12.sp, lineHeight = 16.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val manage = granted && access != GalleryAccess.Full
                    Box(
                        Modifier.floatingClick(!working, click = if (manage) authorize else changeSize)
                            .size(40.dp).alpha(if (working) .4f else 1f)
                            .background(palette.surface.copy(.85f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (manage) I.Settings else if (expanded) I.ExpandMore else I.ExpandLess,
                            if (manage) ui("管理访问") else if (expanded) ui("收起相册") else ui("展开相册"),
                            Modifier.size(22.dp), ink,
                        )
                    }
                }
                Box(Modifier.align(Alignment.TopCenter).fillMaxWidth(.5f).height(if (compact) 18.dp else 22.dp)
                    .pickerAction(!working, changeSize)
                    .semantics { contentDescription = if (expanded) ui("收起相册") else ui("展开相册") },
                    contentAlignment = Alignment.Center) {
                    Spacer(Modifier.width(36.dp).height(4.dp)
                        .background(muted.copy(alpha = .34f), CircleShape))
                }
            }
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f)
                    .clip(RoundedCornerShape(topStart = radius, topEnd = radius))
                    .background(palette.surface)
                    .padding(horizontal = gap),
                state = list,
                verticalArrangement = Arrangement.spacedBy(gap),
                contentPadding = PaddingValues(bottom = footer),
            ) {
                items((gallery.size + 2) / 3) { row ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        repeat(3) { col ->
                            cell(row * 3 + col, Modifier.weight(1f).aspectRatio(1f))
                        }
                    }
                }
                if (items.isEmpty() && (gallery.isEmpty() || !granted || loading || failed))
                    item(key = "empty") {
                        Column(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 190.dp)
                                .background(palette.surfaceVariant.copy(alpha = .43f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (loading) Spinner()
                            else {
                                Text(
                                    when {
                                        failed -> ui("无法加载最近项目")
                                        granted -> ui("没有可见的照片或视频")
                                        else -> ui("在这里浏览照片和视频")
                                    },
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (!granted)
                                    Text(
                                        ui("也可直接使用系统相册"),
                                        Modifier.padding(top = 5.dp),
                                        color = muted,
                                        fontSize = 13.sp,
                                    )
                                val (label, action) =
                                    when {
                                        failed -> ui("重试") to retry
                                        granted -> ui("系统相册") to system
                                        else -> ui("允许访问") to authorize
                                    }
                                Box(
                                    Modifier.padding(top = 15.dp)
                                        .pickerAction(!working, action)
                                        .background(accent.copy(alpha = .14f), CircleShape)
                                        .padding(horizontal = 16.dp, vertical = 10.dp)
                                ) {
                                    Text(label, color = accent, fontSize = 14.sp)
                                }
                            }
                        }
                    }
                if (items.isNotEmpty())
                    item(key = "more") {
                        Box(
                            Modifier.fillMaxWidth().height(54.dp).pickerAction(!working, system),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(ui("从系统相册选择更多"), color = accent, fontSize = 14.sp)
                        }
                    }
            }
        }
    }) {
        Column(
            Modifier.navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = if (compact) 5.dp else 11.dp)
                .widthIn(max = 520.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 9.dp),
        ) {
            val message =
                notice
                    ?: if (selectedInfo.any { it.uri in selected && it.video }) ui("视频将作为文件添加")
                    else null
            if (message != null)
                Text(
                    message,
                    Modifier.clip(RoundedCornerShape(16.dp))
                        .background(Color(0xdd151519))
                        .padding(horizontal = 14.dp, vertical = if (compact) 4.dp else 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    color = Color.White,
                    fontSize = 13.sp,
                    lineHeight = if (compact) 17.sp else TextUnit.Unspecified,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            AnimatedVisibility(
                visible = hasSelection,
                enter = if (motion) fadeIn(tween(PaseoMotion.Fade)) +
                    scaleIn(spring(dampingRatio = .78f, stiffness = 520f), initialScale = .9f) +
                    expandVertically(tween(PaseoMotion.Resize), expandFrom = Alignment.Bottom, clip = false)
                else EnterTransition.None,
                exit = if (motion) fadeOut(tween(PaseoMotion.Fade)) +
                    scaleOut(tween(PaseoMotion.Fade), targetScale = .9f) +
                    shrinkVertically(tween(PaseoMotion.Resize), shrinkTowards = Alignment.Bottom, clip = false)
                else ExitTransition.None,
            ) {
                // Keep the last frame during exit without letting a stale remove tap re-add a file.
                var lastItems by remember { mutableStateOf(emptyList<GalleryItem>()) }
                var lastCount by remember { mutableIntStateOf(0) }
                val shown = if (hasSelection) selectedInfo.filter { it.uri in selected } else lastItems
                val count = if (hasSelection) selected.size else lastCount
                if (hasSelection) SideEffect {
                    lastItems = shown
                    lastCount = count
                }
                val enabled = hasSelection && !working
                Row(
                    Modifier.fillMaxWidth().glass(backdrop, 28.dp, glass).padding(if (compact) 3.dp else 6.dp)
                        .then(if (hasSelection) Modifier else Modifier.clearAndSetSemantics {}),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LazyRow(
                        Modifier.weight(1f).height(46.dp),
                        userScrollEnabled = enabled,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        items(shown, key = { it.uri }) { item ->
                            val movement = if (motion) Modifier.animateItem(
                                fadeInSpec = tween(PaseoMotion.Fade),
                                placementSpec = tween(PaseoMotion.Move),
                                fadeOutSpec = tween(PaseoMotion.Fade),
                            ) else Modifier
                            Row(
                                movement.height(46.dp)
                                    .clip(RoundedCornerShape(15.dp))
                                    .background(palette.surfaceVariant),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (item.visual) {
                                    AttachmentArtwork(
                                        item,
                                        loader,
                                        Modifier.size(46.dp).pickerAction(enabled) {
                                            preview(item.uri)
                                        }.semantics { if (enabled) onClick(label = ui("预览"), action = null) },
                                    )
                                } else {
                                    Icon(
                                        I.Description,
                                        null,
                                        Modifier.padding(start = 6.dp).size(18.dp),
                                        tint = muted,
                                    )
                                    Text(
                                        item.name,
                                        Modifier.widthIn(max = 92.dp).padding(start = 5.dp),
                                        fontSize = 13.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Action(I.Close, ui("移除 {0}", item.name), Modifier.size(36.dp), muted,
                                    enabled = enabled) { if (enabled) toggle(item.uri) }
                            }
                        }
                    }
                    Box(
                        Modifier.padding(start = 7.dp)
                            .floatingClick(enabled, click = confirm)
                            .background(accent, CircleShape)
                            .height(46.dp)
                            .widthIn(min = 96.dp)
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (working) Spinner(Modifier.size(20.dp).semantics {
                            contentDescription = ui("正在处理附件…")
                        }, color = palette.onPrimary)
                        else AnimatedContent(
                            targetState = count,
                            transitionSpec = {
                                if (motion) {
                                    val direction = if (targetState > initialState) 1 else -1
                                    (fadeIn(tween(PaseoMotion.Fade)) +
                                        slideInVertically(tween(PaseoMotion.Move)) { direction * it / 2 })
                                        .togetherWith(fadeOut(tween(PaseoMotion.Fade)) +
                                            slideOutVertically(tween(PaseoMotion.Move)) { -direction * it / 2 })
                                } else (EnterTransition.None togetherWith ExitTransition.None).using(null)
                            },
                            label = "Attachment count",
                        ) { value ->
                            Text(
                                ui("添加 ({0})", value),
                                color = palette.onPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().then(if (working) Modifier else Modifier.islandMotion())
                    .glass(backdrop, 34.dp, glass)
                    .padding(if (compact) 3.dp else 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AttachmentShortcut(ui("相册"), I.PhotoLibrary, compact, !working, system)
                AttachmentShortcut(ui("文件"), I.Description, compact, !working, files)
                AttachmentShortcut(ui("相机"), I.PhotoCamera, compact, !working, shoot)
            }
        }
    }
}

// Measure the floating controls first, including the navigation bar, any notice and the
// selection tray's current animation frame. Keep the gallery behind them for the glass effect.
@Composable
internal fun GalleryLayout(
    backdrop: CouiBackdrop,
    capture: Boolean,
    content: @Composable (Dp, Modifier) -> Unit,
    controls: @Composable () -> Unit,
) {
    SubcomposeLayout(Modifier.fillMaxSize()) { bounds ->
        val footer = subcompose("controls", controls).single()
            .measure(bounds.copy(minWidth = 0, minHeight = 0))
        val clearance = footer.height.toDp() + 6.dp
        val gallery = subcompose("gallery") {
            // The header samples the host window. Only the two floating rows read the grid.
            // Quantize the capture height so selecting an image doesn't resize the texture every frame.
            val dock = 32.dp * kotlin.math.ceil(clearance / 32.dp)
            val layers = rememberDockBackdrop(backdrop, capture, bounds.maxHeight, dock)
            Box(Modifier.fillMaxSize()) {
                content(clearance, layers.body)
                layers.strip?.let { Spacer(it.align(Alignment.BottomCenter)) }
            }
        }.single().measure(bounds)
        layout(gallery.width, gallery.height) {
            gallery.placeRelative(0, 0)
            footer.placeRelative((gallery.width - footer.width) / 2, gallery.height - footer.height)
        }
    }
}

@Composable
private fun RowScope.AttachmentShortcut(
    title: String,
    icon: ImageVector,
    compact: Boolean,
    enabled: Boolean,
    open: () -> Unit,
) {
    // These launch external actions. Only highlight the current press or keyboard focus.
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val emphasis by animateFloatAsState(
        if (pressed || focused) 1f else 0f,
        if (LocalMotion.current) tween(if (pressed) 60 else PaseoMotion.Fade) else snap(),
        label = "Attachment action press",
    )
    val tint = lerp(ink, accent, emphasis)
    Column(
        Modifier.weight(1f)
            .heightIn(min = if (compact) 48.dp else 57.dp)
            .clip(CircleShape)
            .background(accent.copy(alpha = .16f * emphasis))
            .then(if (enabled) Modifier.tactile(source, open) else Modifier.inactivePickerAction())
            .semantics { role = Role.Button },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(23.dp), tint)
        Text(
            title,
            Modifier.padding(top = 1.dp),
            tint,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun GalleryCell(
    item: GalleryItem,
    loader: ImageLoader,
    modifier: Modifier,
    order: Int,
    enabled: Boolean,
    preview: (String) -> Unit,
    toggle: (String) -> Unit,
) {
    val checked = order > 0
    val shrink by
        animateFloatAsState(
            if (checked) .89f else 1f,
            if (LocalMotion.current) spring(dampingRatio = .77f, stiffness = 600f) else snap(),
            label = ui("照片选择"),
        )
    Box(
        modifier
            .background(if (checked) accent.copy(alpha = .18f) else palette.surfaceVariant)
            .clickable(enabled = enabled, onClickLabel = ui("预览")) { preview(item.uri) }
    ) {
        Box(
            Modifier.fillMaxSize()
                .scale(shrink)
                .then(if (checked) Modifier.clip(RoundedCornerShape(12.dp)) else Modifier)
        ) {
            AttachmentArtwork(item, loader, Modifier.fillMaxSize())
            if (item.video)
                Row(
                    Modifier.align(Alignment.BottomStart)
                        .padding(5.dp)
                        .background(Color.Black.copy(alpha = .62f), CircleShape)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(I.PlayArrow, ui("视频"), Modifier.size(15.dp), Color.White)
                    if (item.durationMs > 0) {
                        val seconds = item.durationMs / 1000
                        Text(
                            String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60),
                            color = Color.White,
                            fontSize = 12.sp,
                        )
                    }
                }
        }
        AttachmentSelection(
            item, order, Modifier.align(Alignment.TopEnd).size(44.dp), enabled = enabled,
        ) { toggle(item.uri) }
    }
}

@Composable
internal fun AttachmentSelection(
    item: GalleryItem,
    order: Int,
    modifier: Modifier,
    enabled: Boolean = true,
    toggle: () -> Unit,
) {
    val checked = order > 0
    Box(
        modifier
            .then(if (enabled) Modifier.tactile(toggle) else Modifier.alpha(.4f))
            .semantics(mergeDescendants = true) {
                role = Role.Checkbox
                toggleableState = androidx.compose.ui.state.ToggleableState(checked)
                contentDescription =
                    if (checked) ui("第 {0} 项，取消选择 {1}", order, item.name) else ui("选择 {0}", item.name)
                if (!enabled) disabled()
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(26.dp)
                .background(if (checked) accent else Color.Black.copy(alpha = .3f), CircleShape)
                .border(2.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (checked)
                Text(
                    "$order",
                    color = palette.onPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
        }
    }
}
