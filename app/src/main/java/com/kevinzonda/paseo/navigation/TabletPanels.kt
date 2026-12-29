package com.kevinzonda.paseo.navigation

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui

internal enum class TabletPaneKind { Files, Tools, Agents }

internal val LocalTabletPanels = compositionLocalOf<TabletPanels?> { null }
internal val LocalTabletPaneTabs = compositionLocalOf { false }
internal val LocalSessionToggle = compositionLocalOf<(() -> Unit)?> { null }
internal val LocalSessionsShown = compositionLocalOf { false }
// Read during drawing or placement. Only a collapsible tablet pane has a reveal fraction.
internal val LocalSessionReveal = compositionLocalOf<(() -> Float)?> { null }

// Layout preferences persist, but never persist a live task, callback or file path to disk.
internal class TabletWorkspace(context: Context) {
    private val prefs = context.getSharedPreferences("tablet_layout", Context.MODE_PRIVATE)
    var collapsed by mutableStateOf(prefs.getBoolean("collapsed", false))
        private set
    val enlarged = mutableStateOf(prefs.getBoolean("wide", false))
    var filesOwner: Pair<String?, String>? = null
    private var lastVisit: TabletVisit? = null

    fun visit(owner: Pair<String?, String>) =
        lastVisit?.takeIf { it.owner == owner } ?: TabletVisit(owner).also { lastVisit = it }

    fun collapse(value: Boolean) {
        collapsed = value
        prefs.edit().putBoolean("collapsed", value).apply()
    }

    fun sizing(landscape: Boolean, width: Int) = TabletSizing(prefs, landscape, width)

    fun saveWidth() {
        if (prefs.getBoolean("wide", false) != enlarged.value)
            prefs.edit().putBoolean("wide", enlarged.value).apply()
    }
}

// The activity can rebuild the navigation host before saveable state is restored.
// Retain only identifiers for the current chat, never UI objects or message contents.
internal class TabletVisit(val owner: Pair<String?, String>) {
    var turns = emptySet<String>()
    var tool: String? = null
    var focus: String? = null
    var agents = false
    var selected = TabletPaneKind.Files
}

internal data class TabletPage(val close: () -> Unit, val render: @Composable () -> Unit)

@Stable
internal class TabletPanels(val visit: TabletVisit? = null) {
    // Restoring the live task list often finishes after the file preview has mounted.
    // Reattach those tabs silently, without overriding a later user selection.
    private val restoring = mutableSetOf<TabletPaneKind>().apply {
        if (visit?.agents == true) add(TabletPaneKind.Agents)
        if (visit?.tool != null) add(TabletPaneKind.Tools)
    }
    private val initial = visit?.selected
    private val pages = mutableStateMapOf<TabletPaneKind, TabletPage>()
    var selected by mutableStateOf(TabletPaneKind.Files)
        private set
    val tabs get() = TabletPaneKind.entries.filter { it == TabletPaneKind.Files || it in pages }

    fun show(kind: TabletPaneKind) {
        restoring.clear()
        if (kind == TabletPaneKind.Files || kind in pages) selected = kind
        visit?.selected = selected
    }

    fun attach(kind: TabletPaneKind, page: TabletPage) {
        pages[kind] = page
        if (kind == TabletPaneKind.Agents) visit?.agents = true
        if (restoring.remove(kind)) {
            if (initial == kind) selected = kind
        } else show(kind)
    }

    fun detach(kind: TabletPaneKind, page: TabletPage) {
        if (pages[kind] !== page) return
        pages.remove(kind)
        if (selected == kind) selected = pages.keys.firstOrNull() ?: TabletPaneKind.Files
    }

    fun closeAll() {
        show(TabletPaneKind.Files)
        visit?.agents = false
        visit?.tool = null
        visit?.focus = null
        pages.values.toList().forEach { it.close() }
    }

    @Composable
    fun Content() {
        val page = pages[selected] ?: return
        key(selected) { page.render() }
    }
}

// The conversation owns the live selection. The sibling pane owns its presentation.
@Composable
internal fun TabletPane(kind: TabletPaneKind, onClose: () -> Unit, content: @Composable () -> Unit) {
    val panels = LocalTabletPanels.current ?: return
    val close by rememberUpdatedState(onClose)
    val body by rememberUpdatedState(content)
    val page = remember { TabletPage({ close() }) { body() } }
    DisposableEffect(panels, kind) {
        panels.attach(kind, page)
        onDispose { panels.detach(kind, page) }
    }
}

@Composable
internal fun TabletPaneBody(
    panels: TabletPanels,
    enlarged: MutableState<Boolean>,
    locked: Boolean,
    close: () -> Unit,
    filesContent: @Composable () -> Unit,
) {
    val tabs = panels.tabs
    val hasTabs = tabs.size > 1 && !locked
    Column(Modifier.fillMaxSize().background(palette.background)) {
        if (hasTabs) Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterTabs(
                tabs.map {
                    when (it) {
                        TabletPaneKind.Files -> ui("文件")
                        TabletPaneKind.Tools -> ui("工具")
                        TabletPaneKind.Agents -> ui("任务")
                    }
                },
                tabs.indexOf(panels.selected), Modifier.weight(1f),
            ) { panels.show(tabs[it]) }
            if (LocalWorkspaceLayout.current.hingeGap == null) Action(if (enlarged.value) I.CloseFullscreen else I.OpenInFull,
                if (enlarged.value) ui("还原侧栏") else ui("加宽侧栏"), tint = muted,
            ) { enlarged.value = !enlarged.value }
            Action(I.Close, ui("关闭侧栏"), tint = muted, click = close)
        }
        val files = locked || panels.selected == TabletPaneKind.Files
        CompositionLocalProvider(LocalTabletPaneTabs provides hasTabs) {
            Box(Modifier.weight(1f).fillMaxWidth()
                .then(if (hasTabs) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier)) {
                if (files) filesContent()
                else Box(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) { panels.Content() }
            }
        }
    }
}
