package com.kevinzonda.paseo.feature.subagent

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.itos.coui.backdrop.CouiBackdrop
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.TrackAccess
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.finishedManaged
import com.kevinzonda.paseo.core.protocol.managedChild
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.*
import com.kevinzonda.paseo.feature.host.foregroundAgents
import com.kevinzonda.paseo.feature.media.ImageHistory
import com.kevinzonda.paseo.feature.media.LocalImageHistory
import com.kevinzonda.paseo.feature.provider.ProviderIcon
import com.kevinzonda.paseo.navigation.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class SubagentSummary(val approvals: Int, val failed: Int, val running: Int) {
    val signal get() = when {
        approvals > 0 -> "approval"
        failed > 0 -> "error"
        running > 0 -> "running"
        else -> "idle"
    }
}

internal fun subagentSummary(children: List<Json>, managed: List<Json>): SubagentSummary {
    var approvals = 0
    var failed = children.count { it.str("status") == "failed" }
    var running = children.count { it.runningChild }
    for (child in managed) {
        when (navigationStatus(child)) {
            "approval" -> approvals++
            "error" -> failed++
            "running" -> running++
        }
    }
    return SubagentSummary(approvals, failed, running)
}

private fun Entry.isSubagentLaunch() =
    type == "tool_call" && item.optJSONObject("detail")?.str("type") == "sub_agent"

// Streaming text shares the immutable prefix. A tool call can itself be the
// changing tail, so check it separately, including replacements and removals.
@Composable
internal fun rememberSubagentLaunches(entries: List<Entry>): List<Entry> {
    val prefix = (entries as? TailSnapshot<Entry>)?.prefixBeforeLast
    val history = prefix ?: entries
    val launches = remember(history) { history.filter { it.isSubagentLaunch() } }
    val tail = if (prefix != null) entries.last() else null
    return if (tail != null && tail.isSubagentLaunch()) remember(launches, tail) { launches + tail }
        else launches
}

@Composable
fun SubagentDock(
    m: PaseoModel,
    parent: Json,
    backdrop: CouiBackdrop,
    modifier: Modifier = Modifier,
) {
    val state = m.subagents
    val uid = m.active?.uid.orEmpty()
    val client = m.daemon
    val keyboard = LocalSoftwareKeyboardController.current
    val id = parent.id
    val active = m.agentId == id
    if (!active) return

    val launches = rememberSubagentLaunches(m.entries)
    LaunchedEffect(uid, id, launches) {
        state.bind(uid, id)
        state.observeLaunches(launches)
    }
    LaunchedEffect(uid, client, id, state.revision) {
        state.bind(uid, id)
        state.setOnline(client != null)
        if (client != null && TrackAccess(m.info).provider)
            state.loadList(client, id)
    }
    val panels = LocalTabletPanels.current
    LaunchedEffect(state.visible, panels) {
        if (state.visible && panels == null) keyboard?.hide()
    }
    val children = state.all
    val server = m.info.str("serverId")
    val agents = m.foregroundAgents
    val managed = remember(agents, server, id) { agents.filter { it.managedChild(server, id) } }
    val summary = remember(children, managed) { subagentSummary(children, managed) }
    val running = summary.running
    var flash by remember(uid, id) { mutableStateOf(false) }
    var lastCount by remember(uid, id) { mutableIntStateOf(0) }
    LaunchedEffect(running, client) {
        flash =
            client != null &&
                lastCount > 0 &&
                running == 0 &&
                children.size + managed.size > 0 && managed.all { it.finishedManaged } &&
                children.all { it.str("status") == "completed" }
        lastCount = running
        if (flash) {
            delay(2400)
            flash = false
        }
    }
    val online = client != null
    val signal = if (flash && summary.signal == "idle") "completed" else summary.signal
    val label =
        when (signal) {
            "approval" -> ui("{0} 个待批准", displayCount(summary.approvals))
            "running" -> ui("{0} 个运行中", running)
            "error" -> ui("{0} 个失败", summary.failed)
            "completed" -> ui("已完成")
            else -> ui("子代理 {0}", children.size + managed.size)
        }
    val maxWidth = (LocalConfiguration.current.screenWidthDp / 2 - 48).coerceAtLeast(96).dp
    val show = children.isNotEmpty() || managed.isNotEmpty()
    TaskDockSlot(if (show) signal to label else null, modifier) { (shownSignal, shownLabel) ->
        TaskDockButton(
            backdrop, m.glass,
            onClick = {
                if (show) {
                    state.showList()
                    panels?.show(TabletPaneKind.Agents)
                }
            },
            running = shownSignal == "running" && online,
            modifier = Modifier.widthIn(max = maxWidth).semantics(mergeDescendants = true) {
                if (shownSignal == "approval" || shownSignal == "error") liveRegion = LiveRegionMode.Polite
                stateDescription = ui("子代理，{0}", shownLabel)
            },
        ) {
            if (shownSignal == "completed") Icon(I.CheckCircle, null, Modifier.size(15.dp), tint = green)
            else if (shownSignal == "idle") Icon(I.AccountTree, null, Modifier.size(15.dp), tint = muted)
            else StatusDot(shownSignal, size = 14.dp, animate = online)
            Text(
                shownLabel,
                Modifier.weight(1f, false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
    if (state.visible) key(uid, id) { SubagentPresentation(m, parent, children, managed) }
}

@Composable
internal fun SubagentPresentation(m: PaseoModel, parent: Json, children: List<Json>, managed: List<Json>) {
    val state = m.subagents
    if (LocalTabletPanels.current == null) SubagentPanel(m, parent, state, children, managed)
    else TabletPane(TabletPaneKind.Agents, state::dismiss) {
        SubagentPanel(m, parent, state, children, managed, pane = true)
    }
}

@Composable
private fun SubagentPanel(
    m: PaseoModel,
    parent: Json,
    state: Subagents,
    children: List<Json>,
    managed: List<Json>,
    pane: Boolean = false,
) {
    val client = m.daemon
    val selected = state.selected
    val record = state.find(selected)
    val detail = selected.isNotEmpty()
    val title = if (detail) record?.childTitle ?: selected else ui("子代理")
    val refreshList = !detail && client != null && !state.loading
    val body: @Composable ColumnScope.() -> Unit = {
        if (!detail) {
            if (client != null && state.loading && children.isEmpty() && managed.isEmpty())
                BusyLine(Modifier.fillMaxWidth())
            if (client != null && state.failure)
                Hint(ui("子代理列表同步失败，可点刷新重试"), Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            val providerRows = remember(children) { children.sortedByDescending { it.str("status") == "failed" } }
            val managedRows = remember(managed) {
                managed.sortedBy {
                    when (navigationStatus(it)) {
                        "approval" -> 0
                        "error" -> 1
                        else -> 2
                    }
                }
            }
            ChildDirectory(m, parent, providerRows, managedRows, pane)
        } else
            key(selected) {
                val child = record ?: json("id" to selected, "title" to selected)
                Column(Modifier.fillMaxWidth().fillMaxHeight(if (pane) 1f else .93f)) {
                    val headerInset = 20.dp
                    Row(
                        Modifier.fillMaxWidth().padding(start = headerInset, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProviderIcon(child.str("provider", parent.str("provider")))
                        ChildProgress(state, child, client != null, rememberChildClock(),
                            Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp))
                        if (client != null && !pane)
                            Action(I.Refresh, ui("刷新执行记录"), tint = muted, click = state::refreshDetail)
                    }
                    val desc = child.str("description")
                    // Leave room for the live execution history while typing in the main chat.
                    val typing = pane && WindowInsets.ime.getBottom(LocalDensity.current) > 0
                    if (!typing && desc.isNotBlank() && desc != child.childTitle)
                        Text(
                            desc,
                            Modifier.padding(start = headerInset, top = 2.dp, end = headerInset, bottom = 6.dp),
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    Box(Modifier.padding(vertical = 5.dp).fillMaxWidth().height(1.dp).background(palette.outlineVariant))
                    ChildHistory(m, state, Modifier.weight(1f))
                    val nested = state.find(child.str("parentSubagentId"))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(palette.outlineVariant))
                    LinkButton(state::openParent, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        ProviderIcon(
                            nested?.str("provider") ?: parent.str("provider"),
                            size = 18.dp,
                        )
                        Text(
                            nested?.childTitle ?: parent.title,
                            Modifier.weight(1f).padding(horizontal = 8.dp),
                            color = ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 14.sp,
                        )
                        Icon(I.Reply, null, Modifier.size(17.dp))
                        Text(ui("返回父会话"), Modifier.padding(start = 5.dp),
                            fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
    }
    if (pane) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (detail) Action(I.ArrowBack, ui("返回子代理列表"), click = state::showList)
                Text(
                    title,
                    Modifier.weight(1f).padding(horizontal = 8.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Medium,
                    fontSize = 16.sp,
                )
                if (refreshList) Action(I.Refresh, ui("刷新子代理"), tint = muted, click = state::refresh)
                if (detail && client != null)
                    Action(I.Refresh, ui("刷新执行记录"), tint = muted, click = state::refreshDetail)
            }
            body()
        }
    } else PaseoSheet(
        close = state::dismiss,
        title = title,
        back = if (detail) sheetAction(I.ArrowBack, ui("返回子代理列表"), state::showList) else null,
        trailing = if (refreshList) sheetAction(I.Refresh, ui("刷新子代理"), state::refresh) else null,
        content = body,
    )
}

// Share one timer across mounted running children. Completed and disconnected
// children neither keep it running nor recompose on its ticks.
internal class ChildClock(
    private val scope: CoroutineScope,
    private val lifecycle: Lifecycle,
    private val wallTime: () -> Long = System::currentTimeMillis,
) {
    private var now by mutableLongStateOf(wallTime())
    private var readers = 0
    private var ticker: Job? = null

    @Composable
    fun read(): Long {
        DisposableEffect(this) {
            if (++readers == 1) ticker = scope.launch {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (true) {
                        now = wallTime()
                        delay(1_000)
                    }
                }
            }
            onDispose {
                if (--readers == 0) {
                    ticker?.cancel()
                    ticker = null
                }
            }
        }
        return now
    }
}

@Composable
internal fun rememberChildClock(): ChildClock {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return remember(scope, lifecycle) { ChildClock(scope, lifecycle) }
}

@Composable
internal fun ChildLine(
    state: Subagents, child: Json, online: Boolean, clock: ChildClock, end: @Composable () -> Unit,
) {
    val nested = state.find(child.str("parentSubagentId"))
    Row(
        Modifier.fillMaxWidth()
            .clickable { state.showChild(child.id) }
            .padding(horizontal = 17.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderIcon(child.str("provider"), size = 21.dp)
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                child.childTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.Medium,
                fontSize = 16.sp,
            )
            val desc =
                listOfNotNull(nested?.childTitle, child.str("description"), child.str("subtitle"))
                    .filter { it.isNotBlank() && it != child.childTitle }
                    .distinct()
                    .joinToString("  ")
            if (desc.isNotEmpty())
                Text(
                    desc,
                    color = muted,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            ChildProgress(state, child, online, clock)
        }
        end()
    }
}

@Composable
private fun ChildProgress(
    state: Subagents,
    child: Json,
    online: Boolean,
    clock: ChildClock,
    modifier: Modifier = Modifier,
) {
    val ticking = online && child.runningChild && child.str("createdAt").isNotEmpty()
    val now = if (ticking) clock.read() else System.currentTimeMillis()
    val status = child.str("status")
    val text =
        when (status) {
            "running" -> ui("运行中")
            "completed" -> ui("已完成")
            "failed" -> ui("失败")
            "canceled" -> ui("已取消")
            else -> ui("启动记录")
        }
    val elapsed = state.elapsed(child, now)
    val action = if (status == "running") state.nowDoing(child.id) else ""
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (status == "completed") Icon(I.CheckCircle, null, Modifier.size(14.dp), tint = green)
        else
            StatusDot(
                when (status) {
                    "failed" -> "error"
                    "running" -> status
                    else -> "idle"
                },
                size = 13.dp,
                animate = online,
            )
        Text(
            listOf(text, elapsed, action).filter { it.isNotEmpty() }.joinToString("  "),
            color = if (status == "failed") palette.error else muted,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ChildHistory(m: PaseoModel, state: Subagents, modifier: Modifier) {
    val client = m.daemon
    val log = state.history
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val child = state.find(state.selected)
    val turns = rememberTurnExpansion(state.selected)
    val inspector = rememberToolInspector(state.selected)
    val hasOlder = log.cursor != null
    val projection = remember(log, m.chatDisplay, turns.keys, hasOlder, inspector.visibleCallId) {
        StreamProjection(m.chatDisplay, turns.keys, hasOlder, setOfNotNull(inspector.visibleCallId))
    }
    val allRows = remember(projection, log.rows, child?.str("status"), child?.str("updatedAt")) {
        log.project(projection, child)
    }
    val rows = turns.visibleRows(allRows)
    val list = rememberLazyListState()
    LaunchedEffect(client, log, state.detailRevision) {
        if (client != null && TrackAccess(m.info).provider) state.loadHistory(client)
    }
    LaunchedEffect(log.needsRefresh, log.loading, client) {
        if (client != null && log.needsRefresh && !log.loading) {
            delay(200)
            state.refreshDetail()
        }
    }
    var following by remember { mutableStateOf(true) }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress to !list.canScrollBackward }
            .collect { (moving, end) -> if (moving || end) following = end }
    }
    LaunchedEffect(rows.firstOrNull()?.id) {
        if (following && !list.isScrollInProgress && rows.isNotEmpty()) list.requestScrollToItem(0)
    }
    val pin = rememberTranscriptPin(list) { following = !list.canScrollBackward }
    val toggleTurn = rememberTurnToggle(list, turns, rows) { following = !list.canScrollBackward }
    val tailAnchor = log.cursor == null && rows.lastOrNull()?.needsTopAnchor == true
    ToolTranscriptBox(modifier.fillMaxWidth(), rows, client != null, inspector, state::openLaunch, state) {
        PrefetchTranscriptMarkdown(list, rows, leadingItems = 0, running = child?.runningChild == true)
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            reverseLayout = true,
            contentPadding = PaddingValues(18.dp, if (tailAnchor) 0.dp else 10.dp, 18.dp, 10.dp),
            verticalArrangement = Arrangement.Top,
        ) {
            turnItems(rows, turns, 12.dp) { row ->
                val anchor = row.id
                val history = remember(log, anchor) { ImageHistory(anchor) { log.rows } }
                CompositionLocalProvider(LocalImageHistory provides history) {
                    StreamMessage(
                        m,
                        row,
                        readOnly = true,
                        onSubagent = state::openLaunch,
                        running = child?.runningChild == true,
                        listState = list,
                        pin = pin,
                        toggleTurn = toggleTurn,
                    )
                }
            }
            if (tailAnchor) item { Spacer(Modifier.height(12.dp)) }
            if (log.cursor != null)
                item("older") {
                    LinkButton(
                        onClick = { scope.launch { client?.let { state.loadHistory(it, true) } } },
                        enabled = client != null && TrackAccess(m.info).provider && !log.loading,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    ) {
                        Text(
                            if (client != null && log.loading) ui("正在加载…") else ui("加载更早的记录")
                        )
                    }
                }
        }
        if (rows.isEmpty())
            Box(Modifier.align(Alignment.Center)) {
                when {
                    client == null -> Empty(I.HourglassEmpty, ui("暂无执行记录"))
                    log.loading ->
                        Spinner(Modifier.size(24.dp), strokeWidth = 2.dp)
                    log.failure -> Empty(I.SyncProblem, ui("暂时无法读取执行记录"), ui("点右上角刷新，或返回父会话"))
                    else -> Empty(I.HourglassEmpty, ui("暂无执行记录"))
                }
            }
        else {
            if (log.failure && client != null)
                LinkButton(
                    state::refreshDetail,
                    Modifier.align(Alignment.TopCenter).background(palette.surface, CircleShape),
                ) {
                    Text(ui("同步失败，点按重试"))
                }
            fun jumpToLatest() {
                scope.launch {
                    if (motion) list.animateScrollToItem(0) else list.scrollToItem(0)
                }
            }
            JumpToLatestButton(
                label = ui("跳到最新记录"),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                onClick = if (list.canScrollBackward) ::jumpToLatest else null,
            )
        }
    }
}
