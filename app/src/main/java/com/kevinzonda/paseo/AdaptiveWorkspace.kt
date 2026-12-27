package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Widths are measured inside horizontal system insets. Never infer tablet mode from orientation.
internal data class WorkspaceLayout(val navigation: Int = 0, val inspector: Int = 0) {
    val split get() = navigation > 0
    fun sessionsWidth(files: Boolean) = if (files && inspector == 0) 0 else navigation
}

internal fun workspaceLayout(width: Int, height: Int, fontScale: Float): WorkspaceLayout {
    val extra = ((fontScale - 1f).coerceIn(0f, 1f) * 140).toInt()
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
internal val LocalSessionFilter = staticCompositionLocalOf<MutableState<NavigationFilter>> {
    error("Missing session filter")
}
internal val LocalPanelEditor = staticCompositionLocalOf<MutableState<Boolean>?> { null }
internal val LocalExpandPanel = compositionLocalOf<MutableState<Boolean>?> { null }
internal val LocalInsertReview = compositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun WorkspaceWindow(m: PaseoModel, content: @Composable () -> Unit) {
    val filter = rememberSaveable(m.active?.uid) { mutableStateOf(NavigationFilter.All) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = workspaceLayout(maxWidth.value.toInt(), maxHeight.value.toInt(),
            androidx.compose.ui.platform.LocalDensity.current.fontScale)
        CompositionLocalProvider(LocalWorkspaceLayout provides layout, LocalSessionFilter provides filter) {
            content()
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
    val agents = m.agents
    val groups = remember(agents, online) {
        agents.groupBy { a ->
            when (navigationStatus(a, online)) {
                "approval" -> 0
                "running" -> 1
                "error", "unread" -> 2
                else -> 3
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
                        Hint(m.active?.name.orEmpty() + " · " + m.status)
                    }
                    Action(I.Search, ui("搜索与命令")) { m.navigate(Page.CommandCenter) }
                    Action(I.Settings, ui("设置")) { m.navigate(Page.Settings) }
                }
            }
            groups.forEach { (index, rows) ->
                item {
                    Section(listOf(ui("等待批准"), ui("正在运行"), ui("需要关注"), ui("其他会话"))[index] + " · " + rows.size)
                }
                items(rows, key = { it.id }) { a ->
                    val space = m.spaces.firstOrNull { it.id == a.str("workspaceId") }
                    val status = navigationStatus(a, online)
                    val detail = listOfNotNull(space?.title, navigationStatusLabel(status, a.id in m.cachedIds))
                    Line(
                        if (index == 0) I.RateReview else I.ChatBubbleOutline,
                        a.title, detail.joinToString(" · "),
                        end = { StatusDot(status, size = 15.dp) },
                    ) { m.open(a) }
                }
            }
            if (agents.isEmpty()) item {
                Empty(I.ChatBubbleOutline, ui("还没有会话"))
                if (online) Cta(ui("新建会话")) { m.navigate(Page.NewChat) }
            }
        }
    }
}
