package com.kevinzonda.paseo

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
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil3.ImageLoader
import com.itos.coui.backdrop.*
import java.util.Locale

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
    liveCamera: Boolean,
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
    confirm: () -> Unit,
) {
    val granted = access != GalleryAccess.None
    val subtitle =
        when (access) {
            GalleryAccess.None -> null
            GalleryAccess.Selected -> ui("本机最近添加 · 部分授权")
            GalleryAccess.Photos -> ui("本机最近添加 · 仅照片")
            GalleryAccess.Videos -> ui("本机最近添加 · 仅视频")
            GalleryAccess.Full -> ui("本机最近添加")
        }
    val visible by
        remember(list) {
            derivedStateOf {
                list.layoutInfo.visibleItemsInfo.any {
                    it.key == "camera" && it.offset + it.size > 0
                }
            }
        }
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val gap = 2.dp
    val motion = LocalMotion.current
    val hasSelection = selected.isNotEmpty()
    val footer by animateDpAsState(
        if (hasSelection) 160.dp else 94.dp,
        if (motion) tween(PaseoMotion.Resize) else snap(),
        label = "Gallery bottom clearance",
    )
    @Composable
    fun cell(position: Int, modifier: Modifier) {
        val item = items.getOrNull(position)
        if (item == null) Spacer(modifier)
        else
            key(item.uri) {
                GalleryCell(item, loader, modifier, selected.indexOf(item.uri) + 1, preview, toggle)
            }
    }
    Box(Modifier.fillMaxSize()) {
        val window = com.itos.coui.menu.rememberCouiWindowBackdrop()
        Column(Modifier.fillMaxSize().couiBackdrop(backdrop)) {
            Box(Modifier.fillMaxWidth().then(modifier)) {
                // Keep the gallery's two detents and camera lifecycle. Only its header
                // samples the host window, never the thumbnails or their own controls.
                Box(Modifier.matchParentSize().glassOrSolid(window, 0.dp, glass))
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, top = 18.dp, end = 16.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Action(I.Close, ui("关闭附件"), Modifier.size(40.dp)
                        .background(palette.surface.copy(.85f), CircleShape), click = close)
                    Column(
                        Modifier.weight(1f).heightIn(min = 48.dp).tactile(system)
                            .semantics { onClick(label = ui("系统相册"), action = null) },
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
                    if (granted && access != GalleryAccess.Full)
                        Action(I.Settings, ui("管理访问"), Modifier.size(40.dp)
                            .background(palette.surface.copy(.85f), CircleShape), click = authorize)
                    else
                        Action(if (expanded) I.ExpandMore else I.ExpandLess,
                            if (expanded) ui("收起相册") else ui("展开相册"),
                            Modifier.size(40.dp).background(palette.surface.copy(.85f), CircleShape),
                            click = changeSize)
                }
                Box(Modifier.align(Alignment.TopCenter).fillMaxWidth(.5f).height(22.dp)
                    .tactile(changeSize)
                    .semantics { contentDescription = if (expanded) ui("收起相册") else ui("展开相册") },
                    contentAlignment = Alignment.Center) {
                    Spacer(Modifier.width(36.dp).height(4.dp)
                        .background(muted.copy(alpha = .34f), CircleShape))
                }
            }
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f).background(palette.surface).padding(horizontal = gap),
                state = list,
                verticalArrangement = Arrangement.spacedBy(gap),
                contentPadding = PaddingValues(bottom = bottomInset + footer),
            ) {
                item(key = "camera") {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val side = ((maxWidth - 2 * gap) / 3).coerceAtLeast(1.dp)
                        val height =
                            if (items.isEmpty()) maxOf(190.dp, side * 1.5f) else side * 2 + gap
                        Row(
                            Modifier.fillMaxWidth().height(height),
                            horizontalArrangement = Arrangement.spacedBy(gap),
                        ) {
                            CameraTile(
                                Modifier.width(side)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(topStart = 17.dp)),
                                liveCamera && visible,
                                shoot,
                            )
                            if (items.isEmpty()) {
                                Column(
                                    Modifier.weight(1f)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(topEnd = 17.dp))
                                        .background(palette.surfaceVariant.copy(alpha = .43f))
                                        .padding(horizontal = 12.dp),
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
                                                .background(accent.copy(alpha = .14f), CircleShape)
                                                .tactile(action)
                                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                        ) {
                                            Text(label, color = accent, fontSize = 14.sp)
                                        }
                                    }
                                }
                            } else
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(gap),
                                ) {
                                    repeat(2) { row ->
                                        Row(
                                            Modifier.fillMaxWidth().height(side),
                                            horizontalArrangement = Arrangement.spacedBy(gap),
                                        ) {
                                            cell(row * 2, Modifier.weight(1f).fillMaxHeight())
                                            cell(
                                                row * 2 + 1,
                                                Modifier.weight(1f)
                                                    .fillMaxHeight()
                                                    .then(
                                                        if (row == 0)
                                                            Modifier.clip(
                                                                RoundedCornerShape(topEnd = 17.dp)
                                                            )
                                                        else Modifier
                                                    ),
                                            )
                                        }
                                    }
                                }
                        }
                    }
                }
                items((items.size - 4).coerceAtLeast(0).let { (it + 2) / 3 }) { row ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        repeat(3) { col ->
                            cell(4 + row * 3 + col, Modifier.weight(1f).aspectRatio(1f))
                        }
                    }
                }
                if (items.isNotEmpty())
                    item(key = "more") {
                        Box(
                            Modifier.fillMaxWidth().height(54.dp).tactile(system),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(ui("从系统相册选择更多"), color = accent, fontSize = 14.sp)
                        }
                    }
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 11.dp)
                .widthIn(max = 520.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(9.dp),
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
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    color = Color.White,
                    fontSize = 13.sp,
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
                    Modifier.fillMaxWidth().glass(backdrop, 28.dp, glass).padding(6.dp)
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
                                        Modifier.size(46.dp).clickable(enabled = enabled, onClickLabel = ui("预览")) {
                                            preview(item.uri)
                                        },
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
                                Action(I.Close, ui("移除 {0}", item.name), Modifier.size(36.dp), muted) {
                                    if (enabled) toggle(item.uri)
                                }
                            }
                        }
                    }
                    Box(
                        Modifier.padding(start = 7.dp)
                            .background(accent, CircleShape)
                            .tactile { if (enabled) confirm() }
                            .height(46.dp)
                            .widthIn(min = 96.dp)
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (working) Spinner(Modifier.size(20.dp), color = palette.onPrimary)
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
                Modifier.fillMaxWidth().islandMotion().glass(backdrop, 34.dp, glass).padding(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AttachmentShortcut(ui("相册"), I.PhotoLibrary, system)
                AttachmentShortcut(ui("文件"), I.Description, files)
                AttachmentShortcut(ui("相机"), I.PhotoCamera, shoot)
            }
        }
    }
}

@Composable
private fun RowScope.AttachmentShortcut(
    title: String,
    icon: ImageVector,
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
            .height(57.dp)
            .clip(CircleShape)
            .background(accent.copy(alpha = .16f * emphasis))
            .tactile(source, open)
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
            .clickable(onClickLabel = ui("预览")) { preview(item.uri) }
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
        Box(
            Modifier.size(44.dp)
                .align(Alignment.TopEnd)
                .tactile { toggle(item.uri) }
                .semantics {
                    role = Role.Checkbox
                    toggleableState = androidx.compose.ui.state.ToggleableState(checked)
                    contentDescription =
                        if (checked) ui("第 {0} 项，取消选择 {1}", order, item.name) else ui("选择 {0}", item.name)
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(25.dp)
                    .background(
                        if (checked) accent else Color.Black.copy(alpha = .23f),
                        CircleShape,
                    )
                    .border(2.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (checked)
                    Text(
                        "$order",
                        color = palette.onPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
            }
        }
    }
}
