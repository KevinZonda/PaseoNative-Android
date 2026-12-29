package com.kevinzonda.paseo.feature.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import com.itos.coui.sheet.CouiSheetDefaults
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.design.I
import com.kevinzonda.paseo.design.PaseoSheet
import com.kevinzonda.paseo.design.sheetAction
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.*
import com.kevinzonda.paseo.ui
import kotlin.math.abs

internal val LocalToolInspector = compositionLocalOf<ToolInspector?> { null }

// Keep only ids. A live update can replace the entire Entry or turn a single call into a group.
@Stable
internal class ToolInspector(
    val inline: Boolean,
    private val panels: TabletPanels? = null,
) {
    var visibleCallId by mutableStateOf<String?>(null)
        private set
    var focusId by mutableStateOf<String?>(null)
        private set

    fun open(entries: List<Entry>) {
        if (inline || entries.isEmpty()) return
        select(entries.first().id, null)
    }

    private fun select(id: String, focus: String?) {
        // Reopening the same call from the transcript must also switch away from Files.
        if (visibleCallId == id) panels?.show(TabletPaneKind.Tools)
        focusId = focus
        visibleCallId = id
        panels?.visit?.tool = id
        panels?.visit?.focus = focus
    }

    fun reveal(rows: List<StreamRow>, target: String) {
        if (inline) return
        val row = rows.firstOrNull { it.type == "tool_call" && it.containsId(target) } ?: return
        val entry = row.entries.first { it.id == target }
        if (entry.isQuestionCall && entry.toolStatus == "completed" &&
            entry.item.obj("detail").str("text").isNotBlank()) return
        select(target, target)
    }

    fun dismiss() {
        panels?.visit?.tool = null
        panels?.visit?.focus = null
        visibleCallId = null
        focusId = null
    }

    companion object {
        fun forPane(panels: TabletPanels) = ToolInspector(inline = false, panels = panels).apply {
            panels.visit?.let { visit -> visit.tool?.let { select(it, visit.focus) } }
        }

        fun paneSaver(panels: TabletPanels) = listSaver<ToolInspector, String>(
            save = { listOfNotNull(it.visibleCallId, it.focusId) },
            restore = { ids ->
                ToolInspector(inline = false, panels = panels).apply {
                    select(ids.first(), ids.getOrNull(1))
                }
            },
        )
    }
}

@Composable
internal fun rememberToolInspector(owner: String? = null): ToolInspector {
    val split = LocalWorkspaceLayout.current.split
    val panels = LocalTabletPanels.current
    // Nested transcripts in the right pane still expand inline.
    if (!split || panels == null) return remember(owner, split) { ToolInspector(inline = split) }
    return key(owner) {
        rememberSaveable(panels, saver = ToolInspector.paneSaver(panels)) {
            ToolInspector.forPane(panels)
        }
    }
}

// Only the first row can change during streaming. Keep one lookup for the
// selected tool in the stable history instead of indexing every tool in the chat.
@Composable
internal fun rememberInspectedRow(rows: List<StreamRow>, id: String): StreamRow? {
    val history = if (rows is StreamingRows) {
        val latest = rows.first()
        if (latest.type == "tool_call" && latest.containsId(id)) return latest
        rows.history
    } else rows
    return remember(history, id) {
        history.firstOrNull { it.type == "tool_call" && it.containsId(id) }
    }
}

// An inspector must outlive its lazy row, e.g. when a new reply pushes it off screen.
@Composable
internal fun ToolInspectorHost(
    rows: List<StreamRow>,
    connected: Boolean,
    onSubagent: ((Entry) -> Unit)?,
    inspector: ToolInspector = rememberToolInspector(),
    content: @Composable () -> Unit,
) {
    val local = inspector.takeUnless { it.inline }
    CompositionLocalProvider(LocalToolInspector provides local, content = content)
    val id = local?.visibleCallId ?: return
    val row = rememberInspectedRow(rows, id)
    if (row == null) {
        // After recreation the saved selection may arrive before the transcript.
        if (rows.isEmpty() && LocalTabletPanels.current != null) return
        LaunchedEffect(id) { if (inspector.visibleCallId == id) inspector.dismiss() }
        return
    }
    if (LocalTabletPanels.current != null && LocalWorkspaceLayout.current.split) {
        key(id) {
            // Keep the expanded calls and list position while the user checks Files or Tasks.
            // Dispose the saved contents as soon as this tool group is dismissed or replaced.
            val state = rememberSaveableStateHolder()
            TabletPane(TabletPaneKind.Tools, inspector::dismiss) {
                state.SaveableStateProvider(id) {
                    key(inspector.focusId) {
                        ToolInspectorList(row.entries, connected, onSubagent, inspector.focusId, Modifier.fillMaxSize())
                    }
                }
            }
        }
    } else {
        key(inspector, id) {
            ToolInspectorSheet(row.entries, connected, onSubagent, inspector.focusId, inspector::dismiss)
        }
    }
}

private val toolbarHeight =
    CouiSheetDefaults.handleHeight + CouiSheetDefaults.toolbarTopSpacing + CouiSheetDefaults.toolbarHeight

// COUI owns dismissal, nested scrolling and predictive back. Intercept only a vertical swipe
// on the handle / toolbar that moves between the two heights. Never claim a list gesture.
private fun Modifier.toolSheetDrag(full: Boolean, resize: () -> Unit) = pointerInput(full) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.position.y > toolbarHeight.toPx()) return@awaitEachGesture
        var claimed = false
        while (true) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
            if (change.id != down.id || change.isConsumed) break
            val delta = change.position - down.position
            val travel = if (full) delta.y else -delta.y
            if (!claimed) {
                if (delta.getDistance() < viewConfiguration.touchSlop) {
                    if (!change.pressed) break
                    continue
                }
                if (travel < abs(delta.x)) break
                claimed = true
            }
            change.consume()
            if (!change.pressed) {
                if (travel >= 26.dp.toPx()) resize()
                break
            }
        }
    }
}

@Composable
private fun ToolInspectorSheet(
    entries: List<Entry>,
    connected: Boolean,
    onSubagent: ((Entry) -> Unit)?,
    focusId: String?,
    close: () -> Unit,
) {
    var full by rememberSaveable { mutableStateOf(false) }
    val resize = { full = !full }
    PaseoSheet(
        close = close,
        title = ui("工具详情"),
        modifier = Modifier.toolSheetDrag(full, resize),
        trailing = if (full) sheetAction(I.CloseFullscreen, ui("退出全屏"), resize)
            else sheetAction(I.OpenInFull, ui("全屏阅读"), resize),
    ) {
        val density = LocalDensity.current
        val window = LocalWindowInfo.current.containerSize
        val height = with(density) {
            val nav = WindowInsets.navigationBars.getBottom(this).toDp()
            val frame = toolbarHeight + 36.dp + nav // PaseoSheet's body insets
            (window.height.toDp() * (if (full) .95f else .60f) - frame).coerceAtLeast(160.dp)
        }
        ToolInspectorList(entries, connected, onSubagent, focusId, Modifier.fillMaxWidth().height(height))
    }
}

@Composable
private fun ToolInspectorList(
    entries: List<Entry>,
    connected: Boolean,
    onSubagent: ((Entry) -> Unit)?,
    focusId: String?,
    modifier: Modifier,
) {
    val initiallyExpanded = rememberSaveable { focusId ?: entries.singleOrNull()?.id.orEmpty() }
    val initial = if (focusId == null) entries.lastIndex
        else entries.indexOfFirst { it.id == focusId }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    var following by rememberSaveable { mutableStateOf(focusId == null) }
    LaunchedEffect(list) {
        var moving = false
        snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
            if (scrolling) moving = true
            else if (moving) {
                following = !list.canScrollForward
                moving = false
            }
        }
    }
    // Keep the header visible on first open. Once following, anchor below even a
    // multi-screen last item instead of aligning its header to the top again.
    var lastId by remember { mutableStateOf(entries.last().id) }
    LaunchedEffect(entries.last().id) {
        if (lastId != entries.last().id && following && !list.isScrollInProgress)
            list.requestScrollToItem(entries.size)
        lastId = entries.last().id
    }
    TranscriptBox(modifier) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        ) {
            items(entries, key = { it.id }) { entry ->
                ToolEntry(
                    entry, connected, entry.id == initiallyExpanded, onSubagent,
                    pin = {}, // this list is chronological and anchors itself
                    inDetails = true,
                    onToggle = { following = false },
                )
            }
            item { Spacer(Modifier.height(1.dp)) }
        }
        JumpToLatestButton(
            onClick = if (!list.canScrollForward) null else ({
                following = true
                list.requestScrollToItem(entries.size)
            }),
            modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
        )
    }
}
