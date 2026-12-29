package com.kevinzonda.paseo.navigation

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.host.foregroundAgents
import kotlinx.coroutines.flow.map

// Widths are measured inside horizontal system insets. Never infer tablet mode from orientation.
internal data class WorkspaceLayout(
    val navigation: Int = 0,
    val inspector: Int = 0,
    val hingeGap: Int? = null,
) {
    val split get() = navigation > 0
    fun sessionsWidth(files: Boolean) = if (files && inspector == 0) 0 else navigation
}

internal fun fontAllowance(fontScale: Float) = ((fontScale - 1f).coerceIn(0f, 1f) * 140).toInt()

internal fun workspaceLayout(width: Int, height: Int, fontScale: Float): WorkspaceLayout {
    val extra = fontAllowance(fontScale)
    if (height < 480 || width < 760 + extra) return WorkspaceLayout()
    val navigation = when {
        width < 840 -> 268
        width < 940 -> 284
        width < 1440 -> 300
        else -> 332
    }
    // At 1280 dp, allocate 300 / 644 / 336. Preserve at least 560 dp for a third pane.
    val target = (width * 21 / 80).coerceIn(320, 368)
    val inspector = if (width < 1200 + extra) 0 else minOf(target, width - navigation - 560 - extra)
    return WorkspaceLayout(navigation, inspector)
}

internal fun WorkspaceLayout.fileWidth(width: Int, expanded: Boolean): Int = when {
    !split -> minOf(width, 480)
    expanded -> (width - 400).coerceAtMost(820)
    inspector > 0 -> inspector
    else -> (width * 39 / 100).coerceIn(306, 400)
}

internal val LocalWorkspaceLayout = compositionLocalOf { WorkspaceLayout() }
internal val LocalWideWindow = compositionLocalOf { false }
internal val LocalComposerWidth = compositionLocalOf { Dp.Infinity }
// Only the main transcript provides a finite text measure. Nested inspectors, previews
// and non-chat Markdown must keep their own constraints.
internal val LocalChatWidth = compositionLocalOf { Dp.Infinity }

@Composable
internal fun Modifier.chatColumn(limit: Dp = LocalChatWidth.current): Modifier {
    return if (limit == Dp.Infinity) this else fillMaxWidth().wrapContentWidth().widthIn(max = limit).fillMaxWidth()
}

// In a short, wide desktop window the sidebar can disappear without resetting reading preferences.
internal fun wideWorkspace(width: Int, height: Int, split: Boolean) =
    split || width >= 960 || minOf(width, height) >= 600 && width >= 760
// A dialog owns a separate window and cannot inherit the pane's layout modifiers.
internal val LocalWorkspaceInsets = compositionLocalOf { WindowInsets(0, 0, 0, 0) }
internal val LocalSessionFilter = staticCompositionLocalOf<MutableState<NavigationFilter>> {
    error("Missing session filter")
}
internal val LocalPanelEditor = staticCompositionLocalOf<MutableState<Boolean>?> { null }
internal val LocalExpandPanel = compositionLocalOf<MutableState<Boolean>?> { null }
internal val LocalInsertReview = compositionLocalOf<((String) -> Unit)?> { null }

internal data class WorkspaceHinge(val vertical: Boolean, val bounds: IntRect)

// A single vertical hinge can separate navigation from the conversation. Keep the chat
// on the same display when Files temporarily replaces navigation on the leading display.
internal fun bookLayout(
    window: IntRect, hinges: List<WorkspaceHinge>, density: Float, fontScale: Float, rtl: Boolean,
): WorkspaceLayout? {
    val hinge = hinges.singleOrNull()?.takeIf { it.vertical }?.bounds ?: return null
    if (hinge.top > window.top || hinge.bottom < window.bottom || window.height / density < 480) return null
    val start = if (rtl) window.right - hinge.right else hinge.left - window.left
    val end = if (rtl) hinge.left - window.left else window.right - hinge.right
    if (start / density < 280 || end / density < 360 + fontAllowance(fontScale)) return null
    val navigation = (start / density).toInt()
    val contentStart = kotlin.math.ceil((start + hinge.width) / density).toInt()
    return WorkspaceLayout(navigation, hingeGap = contentStart - navigation)
}

@Composable
private fun workspaceHinges(): List<WorkspaceHinge> {
    val activity = LocalActivity.current ?: return emptyList()
    val events = remember(activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).map { info ->
            info.displayFeatures.mapNotNull { feature ->
                if (feature !is FoldingFeature || !feature.isSeparating &&
                    feature.occlusionType != FoldingFeature.OcclusionType.FULL) return@mapNotNull null
                val bounds = feature.bounds
                WorkspaceHinge(
                    feature.orientation == FoldingFeature.Orientation.VERTICAL,
                    IntRect(bounds.left, bounds.top, bounds.right, bounds.bottom),
                )
            }
        }
    }
    return events.collectAsStateWithLifecycle(initialValue = emptyList()).value
}

// WindowManager reports physical window pixels, including the horizontal system insets.
// A separating fold can have zero thickness. Keep the widest/tallest contiguous region,
// preferring the top half in tabletop posture so the keyboard can occupy the bottom.
internal fun workspaceRegion(window: IntRect, hinges: List<WorkspaceHinge>): IntRect {
    if (hinges.isEmpty()) return window
    var regions = listOf(window)
    for ((vertical, bounds) in hinges) {
        regions = regions.flatMap { area ->
            when {
                vertical && bounds.top <= area.top && bounds.bottom >= area.bottom &&
                    bounds.left < area.right && bounds.right > area.left ->
                    listOf(area.copy(right = bounds.left), area.copy(left = bounds.right))
                !vertical && bounds.left <= area.left && bounds.right >= area.right &&
                    bounds.top < area.bottom && bounds.bottom > area.top ->
                    listOf(area.copy(bottom = bounds.top), area.copy(top = bounds.bottom))
                else -> listOf(area)
            }.filter { it.width > 0 && it.height > 0 }
        }
    }
    return regions.maxByOrNull { it.width.toLong() * it.height } ?: window
}

@Composable
internal fun WorkspaceWindow(m: PaseoModel, content: @Composable BoxScope.() -> Unit) {
    val filter = rememberSaveable(m.active?.uid) { mutableStateOf(NavigationFilter.All) }
    val hinges = workspaceHinges()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val safe = WindowInsets.safeDrawing
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val window = IntRect(safe.getLeft(density, direction), 0, width - safe.getRight(density, direction), height)
        val book = when (m.page) {
            Page.Home, Page.Chat, Page.NewChat -> if (m.active != null)
                bookLayout(window, hinges, density.density, density.fontScale, direction == LayoutDirection.Rtl)
                else null
            else -> null
        }
        val region = if (book != null) window else workspaceRegion(window, hinges)
        val separated = region != window
        val widthDp = with(density) { region.width.toDp().value.toInt() }
        val heightDp = with(density) { region.height.toDp().value.toInt() }
        val layout = book ?: workspaceLayout(widthDp, heightDp, density.fontScale)
        val wide = wideWorkspace(widthDp, heightDp, layout.split)
        // Consume the excluded space so child IME and navigation padding apply only
        // where they actually overlap the selected pane.
        val padding = WindowInsets(region.left, region.top, width - region.right, height - region.bottom)
        val landscape = region.width > region.height
        val sizing = if (wide) remember(m, landscape, widthDp) {
            m.tabletWorkspace.sizing(landscape, widthDp)
        } else null
        CompositionLocalProvider(
            LocalDeliveryModel provides m,
            LocalWideWindow provides wide,
            LocalComposerWidth provides (sizing?.composerLimit ?: Dp.Infinity),
            LocalTabletSizing provides sizing,
            LocalWorkspaceLayout provides layout,
            LocalWorkspaceInsets provides padding,
            LocalSessionFilter provides filter,
        ) {
            Box(
                Modifier.fillMaxSize().windowInsetsPadding(padding)
                    .then(if (separated) Modifier.clipToBounds() else Modifier),
                content = content,
            )
        }
    }
}

@Composable
internal fun PaneRule(modifier: Modifier = Modifier) {
    Spacer(modifier.fillMaxHeight().width(1.dp).background(palette.outlineVariant.copy(alpha = .55f)))
}

// Do not open the first chat automatically. Opening it would acknowledge unread notifications.
@Composable
internal fun SessionOverview(m: PaseoModel, modifier: Modifier) {
    val online = m.daemon != null
    val agents = m.foregroundAgents
    val groups = remember(agents) {
        agents.groupBy { a ->
            when (navigationStatus(a)) {
                "approval" -> 0
                "running" -> 1
                "waiting" -> 2
                "error", "unread" -> 3
                else -> 4
            }
        }.toSortedMap()
    }
    Box(modifier.fillMaxHeight().background(palette.surface), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 718.dp).fillMaxSize().statusBarsPadding().navigationBarsPadding(),
            contentPadding = PaddingValues(24.dp, 20.dp, 24.dp, 36.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(ui("会话概览"), fontWeight = FontWeight.SemiBold, fontSize = 25.sp)
                        Hint(m.active?.name.orEmpty())
                    }
                    Action(I.Search, ui("搜索与命令")) { m.navigate(Page.CommandCenter) }
                    Action(I.Settings, ui("设置")) { m.navigate(Page.Settings) }
                }
            }
            groups.forEach { (index, rows) ->
                item {
                    PanelSection(listOf(ui("等待批准"), ui("正在运行"), ui("等待中"), ui("需要关注"), ui("其他会话"))[index] + " " + rows.size, inset = LineInset)
                }
                items(rows, key = { it.id }) { a ->
                    val space = m.activeSession?.workspacesById?.get(a.str("workspaceId"))
                    val status = navigationStatus(a)
                    val detail = listOfNotNull(space?.title, navigationStatusLabel(status, a))
                    Line(
                        if (index == 0) I.RateReview else I.ChatBubbleOutline,
                        a.title, detail.joinToString("  "),
                        end = { StatusDot(status, size = 15.dp, animate = online) },
                    ) { m.open(a) }
                }
            }
            if (agents.isEmpty()) item {
                Empty(I.ChatBubbleOutline, ui("还没有会话"))
                Cta(ui("新建会话")) { m.navigate(Page.NewChat) }
            }
        }
    }
}
