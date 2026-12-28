package com.kevinzonda.paseo

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.itos.coui.backdrop.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest

private val Entry.sentKey get() = item.str("clientMessageId").ifEmpty { item.str("messageId") }

// The echo can beat its receipt by a frame. Keep that tail with the draft
// until the editor can release its height. Never block a slow or lost receipt.
@Composable
internal fun chatEntries(entries: List<Entry>, sendingId: String?): List<Entry> {
    if (sendingId == null) return entries
    val index = entries.indexOfLast { it.type == "user_message" && it.sentKey == sendingId }
    if (index < 0) return entries
    var expired by remember(sendingId) { mutableStateOf(false) }
    LaunchedEffect(sendingId) {
        delay(200)
        expired = true
    }
    return if (expired) entries else entries.subList(0, index)
}

// The receipt and the canonical timeline can arrive in either order. Older
// hosts without a message key can still identify a new prompt by its row.
internal data class SentMessage(val key: String, val previousUser: String?, val inset: Dp) {
    fun visibleIn(entries: List<Entry>): Boolean {
        for (i in entries.indices.reversed()) {
            val entry = entries[i]
            if (entry.type != "user_message") continue
            val id = entry.sentKey
            if (id == key) return true
            if (entry.id == previousUser) return false
            if (id.isEmpty()) return true
        }
        return false
    }
}

@Composable
fun Chat(m: PaseoModel) {
    val a = m.agent ?: return
    DisposableEffect(m) {
        m.mountChat()
        onDispose { m.unmountChat() }
    }
    val change by remember(m) {
        derivedStateOf {
            m.entries.lastOrNull { entry ->
                entry.type == "tool_call" && when (toolKind(entry)) {
                    ToolKind.Write, ToolKind.Edit -> true
                    else -> false
                }
            }
        }
    }
    // Keep only totals after closing the drawer. A new edit, workspace snapshot or
    // host invalidates them without fetching another copy of the diff.
    val summary = remember(m.active?.uid, m.space, m.workspaceId, a.id, change, a.busy) {
        mutableStateOf(workspaceLineSummary(m.space))
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { summary.value = null }
    val owner = m.active?.uid to a.id
    val drawer = rememberSidePanel(m.tabletWorkspace, owner)
    val split = LocalWorkspaceLayout.current.split
    val scope = rememberCoroutineScope()
    SidePanel(
        drawerContent = {
            NavigationDrawerContent(
                m,
                visible = split || drawer.isOpen,
            ) {
                if (!split) scope.launch { drawer.close() }
            }
        },
        drawerState = drawer,
        workspace = m.tabletWorkspace,
        owner = owner,
        filesContent = {
            val insert: (String) -> Unit = { text ->
                m.insertText = text
                if (!split) scope.launch { drawer.close() }
            }
            CompositionLocalProvider(LocalInsertReview provides insert) {
                WorkspaceDrawer(m, summary) { scope.launch { drawer.close() } }
            }
        },
    ) {
        key(m.active?.uid, a.id) {
            if (split) BackPane(enabled = m.page == Page.Chat, close = m::back) {
                Conversation(m, a, drawer, change?.id, summary)
            } else Conversation(m, a, drawer, change?.id, summary)
        }
    }
}

@Composable
private fun Conversation(
    m: PaseoModel,
    a: Json,
    drawer: SidePanelState,
    changesRow: String?,
    summary: State<WorkspaceChangeSummary?>,
) {
    val scope = rememberCoroutineScope()
    val connected = m.daemon != null
    val approvals = a.rows("pendingPermissions").filter { it.id.isNotBlank() }.distinctBy { it.id }
    val questionDrafts = m.activeSession?.questionDrafts ?: return
    val drafts = approvals.associate { req ->
        req.id to key(req.id) {
            val schema = remember(req) { req.questionSchema() }
            remember(questionDrafts, a.id, schema) {
                questionDrafts.open(a.id, req, schema)
            }
        }
    }
    val review = m.notices.reviewFor(a)
    val inlineApprovals = approvals.filterNot { it.id == review }
    if (review.isNotEmpty()) {
        val req = approvals.firstOrNull { it.id == review }
        if (req != null) Sheet(ui("核对请求"), m.notices::finishReview) {
            Column(Modifier.padding(12.dp)) {
                Approval(m, req, drafts.getValue(req.id), reviewing = true)
            }
        } else LaunchedEffect(review) { m.notices.finishReview() }
    }
    fun reviewChanges() {
        val owner = WorkspaceKey(m.active?.uid.orEmpty(), m.workspaceId, m.space?.cwd ?: a.cwd)
        m.explorer.position(owner).tab = ExplorerTab.Changes
        scope.launch { drawer.files() }
    }
    val list = rememberLazyListState(m.chatPosition.first, m.chatPosition.second)
    val origin = m.active?.uid
    DisposableEffect(origin, a.id) {
        onDispose {
            if (m.active?.uid == origin && m.agentId == a.id)
                m.chatPosition = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        }
    }
    val backdrop = rememberCouiBackdrop()
    val density = LocalDensity.current
    val motion = LocalMotion.current
    var chipHeight by remember { mutableIntStateOf(0) }
    // Use the actual animated height, including the first and last few pixels.
    val chipDp = with(density) { chipHeight.toDp() }.let { it + minOf(it, 10.dp) }
    val queue = rememberLiveQueue(m, a.id)
    val menu = remember { mutableStateOf("") }
    val bottom by remember(list) { derivedStateOf { !list.canScrollBackward } }
    val distance = with(density) { 40.dp.toPx() }
    val progress by
        remember(distance) {
            derivedStateOf {
                val layout = list.layoutInfo
                val first = layout.visibleItemsInfo.lastOrNull()
                when {
                    first == null || !list.canScrollForward -> 0f
                    first.index < layout.totalItemsCount - 1 -> 1f
                    else ->
                        ((first.offset + first.size -
                                (layout.viewportEndOffset - layout.afterContentPadding)) /
                                distance)
                            .coerceIn(0f, 1f)
                }
            }
        }
    val pendingQuestions = drafts.filterValues { it.simple }.keys
    val visit = LocalTabletPanels.current?.visit
    val turns = rememberTurnExpansion(a.id, visit?.turns.orEmpty())
    if (visit != null) SideEffect { visit.turns = turns.keys }
    val inspector = rememberToolInspector(a.id)
    val entries = chatEntries(m.entries, m.sendingMessageId)
    val lastEntry = entries.lastOrNull()
    var idleTailId by remember(m.timelineEpoch) { mutableStateOf<String?>(null) }
    if (!a.busy) SideEffect { idleTailId = lastEntry?.id }
    val tailRunning = a.busy && a.activeTurnMatches(lastEntry, idleTailId)
    val allRows = remember(entries, pendingQuestions, m.chatDisplay, tailRunning, turns.keys, m.older, inspector.visibleCallId) {
        streamRows(
            entries, m.chatDisplay, tailRunning, turns.keys, m.older, setOfNotNull(inspector.visibleCallId),
        ).asReversed().let { all ->
            if (pendingQuestions.isEmpty()) all else all.filterNot { row ->
                val entry = row.entries.first()
                entry.isQuestionCall && ("permission-${entry.callId}" in pendingQuestions ||
                    entry.callId in pendingQuestions)
            }
        }
    }
    val rows = turns.visibleRows(allRows)
    val tailAnchor = !m.older && rows.lastOrNull()?.needsTopAnchor == true
    // The inline compaction marker already conveys activity. Keep list offsets in sync.
    val compacting = remember(rows) { rows.any { it.pendingCompaction } }
    val loadingHistory = m.loading && rows.isEmpty() && approvals.isEmpty()
    // The terminal packet can precede idle. Swap the indicator for the
    // actions in one layout, even if the directory still reports busy.
    val running = !loadingHistory && a.busy && approvals.isEmpty() && !compacting &&
        rows.firstOrNull()?.settledFooter(tailRunning) == null
    val leadingItems = inlineApprovals.size + if (running) 1 else 0
    var streamTarget by remember { mutableStateOf("") }
    var reasoningHit by remember(m.page) { mutableStateOf<ReasoningHit?>(null) }
    var following by rememberSaveable {
        mutableStateOf(
            list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
        )
    }
    val reading = remember(list) { StreamReading() }
    // The model survives rotation even when the navigation host recreates its
    // saveable state. A warm conversation switch also supplies m.restoreSpot.
    var resume by remember(list) { mutableStateOf(m.readingSpot(a.id)) }
    val pendingSpot = m.restoreSpot ?: resume
    val restoring by rememberUpdatedState(pendingSpot != null)
    LaunchedEffect(list) {
        var width = 0
        snapshotFlow { list.layoutInfo.viewportSize.width }.collectLatest { next ->
            val previousWidth = width
            width = next
            if (previousWidth == 0 || next == 0) return@collectLatest
            // Let an animated drawer finish resizing before measuring the anchor.
            delay(100)
            if (!following && !restoring && !list.isScrollInProgress && m.jumpTo.isEmpty())
                resume = m.readingSpot(a.id)
        }
    }
    // One tail insertion after hydration. No replay for history, re-entry of a lazy
    // item, or a streamed delta that reuses its row ID. Never animate item placement
    // here: the transcript pins the header of each expanding command separately.
    val tail = rows.firstOrNull()?.id.orEmpty()
    val ready = connected && !m.loading && pendingSpot == null && LocalPageActive.current
    val previous = remember(m.daemon) { object { var tail: String? = null } }
    var arrival by remember(tail, previous, ready, motion) {
        val appended = previous.tail != null && rows.getOrNull(1)?.id.orEmpty() == previous.tail
        mutableStateOf(
            if (motion && ready && following && appended && tail.isNotEmpty() &&
                !list.isScrollInProgress && m.jumpTo.isEmpty()) Animatable(0f)
            else null
        )
    }
    SideEffect { previous.tail = if (ready) tail else null }
    LaunchedEffect(arrival) {
        arrival?.animateTo(1f, tween(PaseoMotion.Move))
        arrival = null
    }
    LaunchedEffect(pendingSpot, rows.size, leadingItems, turns.keys) {
        val spot = pendingSpot ?: return@LaunchedEffect
        if (rows.isEmpty()) return@LaunchedEffect
        val index = rows.indexOfFirst { it.containsId(spot.row) }
        if (index >= 0 && m.jumpTo.isEmpty()) {
            following = false
            if (turns.reveal(rows[index], spot.row)) return@LaunchedEffect
            // A freshly composed list may still have the empty placeholder's item count.
            // Wait for the hydrated rows before restoring the stable anchor and offset.
            snapshotFlow { list.layoutInfo.totalItemsCount }.first { it >= rows.size + leadingItems }
            val row = rows[index]
            reading.restore(list, index + leadingItems, spot.copy(row = row.id), row.type == "assistant_message")
            following = false
        }
        resume = null
        if (m.restoreSpot == spot) m.restoreSpot = null
    }
    fun saveReadingPosition(atEnd: Boolean) {
        if (m.page != Page.Chat || origin != m.active?.uid || restoring) return
        if (atEnd) m.savePosition(a.id, null)
        else reading.capture(list) { id ->
            id.startsWith("turn-summary:") || m.entries.any { it.id == id }
        }?.let { m.savePosition(a.id, it) }
    }
    val pin = rememberTranscriptPin(list) {
        following = bottom
        saveReadingPosition(bottom)
    }
    val toggleTurn = rememberTurnToggle(list, turns, rows, leadingItems) {
        following = bottom
        saveReadingPosition(bottom)
    }
    LaunchedEffect(list) {
        var moved = false
        snapshotFlow { list.isScrollInProgress to bottom }
            .collect { (moving, atEnd) ->
                if (origin != m.active?.uid || restoring) return@collect
                if (moving) moved = true
                if (moved) following = atEnd
                if (!moving && moved && m.page == Page.Chat) {
                    moved = false
                    saveReadingPosition(atEnd)
                }
            }
    }
    var sent by remember(m.daemon) { mutableStateOf<SentMessage?>(null) }
    val pendingSend = sent
    val received = pendingSend?.visibleIn(entries) == true
    LaunchedEffect(tail, running, leadingItems) {
        if (following && !restoring && !list.isScrollInProgress && rows.isNotEmpty())
            list.requestScrollToItem(0)
    }
    LaunchedEffect(pendingSend, received) {
        if (pendingSend == null) return@LaunchedEffect
        if (received) {
            sent = null
            if (!following && !list.isScrollInProgress && !restoring && m.jumpTo.isEmpty()) {
                following = true
                saveReadingPosition(true)
                list.requestScrollToItem(0)
            }
            return@LaunchedEffect
        }
        // Do not retain an inset on a lost echo, or pull a reader back after a drag.
        withTimeoutOrNull(1000) { list.interactionSource.interactions.first { it is DragInteraction.Start } }
        if (sent === pendingSend) sent = null
    }
    LaunchedEffect(m.jumpTo, turns.keys) {
        val target = m.jumpTo
        if (target != "") {
            streamTarget = target
            val index = rows.indexOfFirst { it.containsId(target) }
            if (index >= 0) {
                following = false
                if (turns.reveal(rows[index], target)) return@LaunchedEffect
                list.scrollToItem(index + leadingItems)
                reasoningHit = m.jumpMatch?.let(::ReasoningHit)
                inspector.reveal(rows, target)
            }
            m.jumpMatch = null
            m.jumpTo = ""
        }
    }
    fun jumpToBottom() {
        scope.launch {
            if (motion) list.animateScrollToItem(0) else list.scrollToItem(0)
            following = true
            saveReadingPosition(true)
        }
    }
    val panels = LocalTabletPanels.current
    fun openSubagent(row: Entry) {
        m.subagents.openLaunch(row)
        panels?.show(TabletPaneKind.Agents)
    }
    val outsideInset = remember { mutableStateOf(0.dp) }
    ToolTranscriptBox(
        Modifier.fillMaxSize().background(if (LocalDark.current) palette.background else palette.surface),
        rows, connected, inspector, ::openSubagent,
        contentAlignment = Alignment.TopCenter,
    ) {
        ChatSurface(composer = { viewport, composer ->
            Composer(
                m,
                a,
                backdrop,
                composer,
                viewport,
                jump = if (viewport.singleRow && !bottom) ::jumpToBottom else null,
                pendingCount = inlineApprovals.size,
            ) { key, previousUser ->
                val inset = with(density) { list.layoutInfo.beforeContentPadding.toDp() } + outsideInset.value
                sent = SentMessage(key, previousUser, inset)
            }
        }) { viewport, dockDp ->
            val singleRow = viewport.singleRow
            val spacing = if (singleRow) 6.dp else 14.dp
            // In the keyboard strip, clip the list to the space between system
            // icons and the editor. Keep the same reverse list and reading anchor.
            val held = if (!received && !singleRow && pendingSend != null)
                pendingSend.inset - 12.dp else 0.dp
            // Reserve one full row for tablet task controls, including when reading history.
            // Move the existing bottom inset outside the list so neither text nor hit targets
            // pass underneath the task pills. Keep the same total inset at the live edge.
            val reserveTasks = panels != null && !singleRow && chipHeight > 0
            val inset = maxOf(dockDp + chipDp, held)
            SideEffect { outsideInset.value = if (reserveTasks) inset else 0.dp }
            val padding = viewport.transcriptPadding(if (reserveTasks) 0.dp else inset, if (tailAnchor) spacing else 0.dp)
            ChatTranscript(backdrop, viewport, dockDp, singleRow && list.canScrollForward) {
                LazyColumn(
                    if (reserveTasks) Modifier.fillMaxSize().padding(bottom = inset).clipToBounds()
                    else Modifier.fillMaxSize(),
                    state = list,
                    reverseLayout = true,
                    contentPadding = padding,
                    verticalArrangement = Arrangement.Top,
                ) {
                    inlineApprovals.forEach { req ->
                        item("permission:" + req.id) {
                            Column(Modifier.padding(top = spacing)) { Approval(m, req, drafts.getValue(req.id)) }
                        }
                    }
                    if (running)
                        item("running") {
                            if (!singleRow) Row(
                                Modifier.padding(top = spacing).heightIn(min = ReplyActionHeight - spacing),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                StatusDot("running", size = 15.dp, animate = connected)
                                Hint(ui("正在处理…"), Modifier.padding(start = 9.dp))
                            }
                        }
                    turnItems(rows, turns, spacing) {
                        val enter = if (it.id == tail) arrival else null
                        Column(Modifier.messageArrival(enter)) {
                            CompositionLocalProvider(LocalStreamReading provides reading) {
                                StreamMessage(
                                    m,
                                    it,
                                    onSubagent = ::openSubagent,
                                    highlight = streamTarget,
                                    reasoningHit = if (it.id == streamTarget) reasoningHit else null,
                                    running = tailRunning,
                                    listState = list,
                                    pin = pin,
                                    compact = singleRow,
                                    toggleTurn = toggleTurn,
                                )
                            }
                            // Keep the chip with the summary throughout a turn disclosure. Moving
                            // it to a nested tool would resize the very row we are pinning.
                            if (!singleRow && !m.rich.refused && changesRow != null && !it.nested &&
                                (it.containsId(changesRow) || it.turnSummary?.tools?.any { tool -> tool.id == changesRow } == true)
                            ) {
                                WorkspaceChangesChip(summary.value, ::reviewChanges)
                            }
                        }
                    }
                    if (tailAnchor) item { Spacer(Modifier.height(spacing)) }
                    if (m.older)
                        item("more") {
                            LinkButton(
                                onClick = { m.more() },
                                enabled = connected && !m.paging,
                                modifier = Modifier.fillMaxWidth().padding(bottom = spacing),
                            ) {
                                Text(
                                    if (connected && m.paging) ui("正在加载…") else ui("加载更早的消息")
                                )
                            }
                        }
                }
                if (loadingHistory) Row(
                    Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spinner(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Hint(ui("正在加载…"), Modifier.padding(start = 9.dp))
                }
                if (!m.loading && rows.isEmpty() && !running && approvals.isEmpty())
                    Box(Modifier.align(Alignment.Center)) {
                        val title = when {
                            connected -> ui("开始对话")
                            m.messageTime == 0L -> ui("尚未缓存此会话")
                            else -> ui("暂无消息")
                        }
                        if (singleRow) Hint(title) else Empty(I.ChatBubbleOutline, title)
                    }
            }
            NavigationTabs(m) { count, openTabs ->
                if (!singleRow) ChatIsland(
                    m, a, backdrop, progress,
                    { scope.launch { drawer.open() } }, openTabs, count,
                    onConnection = { menu.value = "connection" },
                ) {
                    ChatFilesAction(drawer, scope)
                    Action(I.MoreHoriz, ui("更多操作"), Modifier.size(48.dp)) { menu.value = "more" }
                }
            }
            // Leave the middle of the dock free for horizontally scrolling task chips.
            var jumpWidth by remember { mutableIntStateOf(0) }
            val jumpInset = if (bottom || inlineApprovals.isEmpty()) 64.dp
                else with(density) { maxOf(64.dp, jumpWidth.toDp() + 20.dp) }
            val arrowBias by animateFloatAsState(
                if (chipHeight > 0) 1f else 0f,
                tween(if (motion) PaseoMotion.Move else 0),
                label = "Scroll button position",
            )
            if (!singleRow) JumpToLatestButton(
                onClick = if (bottom) null else ::jumpToBottom,
                pendingCount = inlineApprovals.size,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = dockDp + 12.dp)
                    .wrapContentWidth(BiasAlignment.Horizontal(arrowBias))
                    .onSizeChanged { jumpWidth = it.width },
                backdrop = backdrop,
                glass = m.glass,
            )
            // Keep task subscriptions and their sheets mounted while typing.
            Row(
                Modifier.align(Alignment.BottomStart)
                    .then(if (singleRow) Modifier.height(0.dp).clipToBounds().clearAndSetSemantics {}
                        else Modifier)
                    .padding(end = jumpInset, bottom = dockDp + 12.dp)
                    .onSizeChanged { chipHeight = it.height },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QueueDock(m, queue, backdrop) { menu.value = "queue" }
                TaskDockRow {
                    SubagentDock(m, a, backdrop)
                    AgentTaskTracks(m, a, backdrop, menu)
                }
            }
        }
    }
    ChatMenus(m, a, menu, queue)
}

@Composable
private fun ChatMenus(m: PaseoModel, a: Json, menu: MutableState<String>, queue: LiveQueue) {
    val close = { menu.value = "" }
    val panels = LocalTabletPanels.current
    fun showSubagents() {
        close()
        m.subagents.showList()
        panels?.show(TabletPaneKind.Agents)
    }
    if (menu.value == "connection") {
        ConnectionSheet(m, close)
        return
    }
    if (m.daemon == null && menu.value != "info" && menu.value != "queue") {
        if (menu.value.isNotBlank())
            Sheet(ui("会话操作"), close) {
                Line(I.Search, ui("查找消息")) {
                    close()
                    m.navigate(Page.Search)
                }
                Line(I.AccountTree, ui("子代理")) { showSubagents() }
                Line(I.Queue, ui("消息队列")) { menu.value = "queue" }
                Line(I.Info, ui("会话详情")) { menu.value = "info" }
                Line(I.Cloud, ui("连接状态")) { menu.value = "connection" }
                Line(I.Settings, ui("设置")) {
                    close()
                    m.navigate(Page.Settings)
                }
            }
        return
    }
    when (menu.value) {
        "more" ->
            Sheet(ui("会话操作"), close) {
                listOf(
                        Triple(I.EditNote, ui("新建会话"), Page.NewChat),
                        Triple(I.Search, ui("查找消息"), Page.Search),
                        Triple(I.Terminal, ui("终端"), Page.Terminal),
                        Triple(I.Difference, ui("Git 与改动"), Page.Git),
                        Triple(I.FolderOpen, ui("文件"), Page.Files),
                        Triple(I.PlayCircleOutline, ui("工作区脚本"), Page.Scripts),
                        Triple(I.Settings, ui("设置"), Page.Settings),
                    )
                    .forEach { (icon, label, page) ->
                        Line(icon, label) {
                            close()
                            m.navigate(page)
                        }
                    }
                val access = TrackAccess(m.info)
                if (access.canListBackgroundWork(a)) Line(I.Terminal, ui("后台任务")) { menu.value = "background" }
                if (access.schedules) Line(I.Schedule, ui("本会话定时任务")) { menu.value = "heartbeats" }
                Line(I.AccountTree, ui("子代理")) { showSubagents() }
                Line(I.Queue, ui("消息队列")) { menu.value = "queue" }
                Line(I.ForkRight, ui("从此会话派生"), ui("将对话历史作为新会话的附件")) {
                    close()
                    m.act {
                        val fork =
                            m.client().rpc("agent.fork_context.request", json("agentId" to a.id))
                        if (m.page == Page.Chat && m.agentId == a.id) {
                            m.forkContext = fork.optJSONObject("attachment") ?: error(ui("暂无可用历史"))
                            m.navigate(Page.NewChat)
                        }
                    }
                }
                Line(I.Edit, ui("重命名")) { menu.value = "rename" }
                Line(I.Sync, ui("重新同步")) {
                    close()
                    m.watch(a.id, true)
                    m.reloadAgent(a.id)
                }
                Line(I.Info, ui("会话详情")) { menu.value = "info" }
                Line(I.Cloud, ui("连接状态")) { menu.value = "connection" }
                Line(I.Archive, ui("归档会话"), color = palette.error) { menu.value = "archive" }
                if (m.info.workspaceAllows("workspace.write"))
                    Line(I.DeleteOutline, ui("永久删除会话"), color = palette.error) { menu.value = "permanent-delete" }
            }
        "queue" -> QueueSheet(m, a.id, queue, close)
        "rename" ->
            Prompt(ui("重命名"), a.title, close = close) {
                m.agentAction("update_agent_request", json("name" to it))
            }
        "permanent-delete" -> DeleteChatDialog(m, a, close)
        "archive" ->
            ArchiveConfirmation(m, setOf(a.id), ui("归档会话？"), a.title, close) {
                if (m.agentId == a.id) m.agentAction("archive_agent_request")
            }
        "info" ->
            Sheet(a.title, close) {
                Line(I.SmartToy, ui("模型"), a.str("model", a.str("provider")))
                Line(I.FolderOpen, ui("工作目录"), a.cwd)
                Line(
                    I.ForkRight,
                    ui("分支"),
                    m.space?.obj("gitRuntime")?.str("currentBranch", "—").orEmpty(),
                )
                val usage = a.obj("lastUsage")
                if (usage.length() > 0)
                    Line(
                        I.DataUsage,
                        ui("上轮用量"),
                        ui("输入 ") +
                            displayCount(usage.optLong("inputTokens")) +
                            ui("  输出 ") +
                            displayCount(usage.optLong("outputTokens")) +
                            " tokens",
                    )
                SelectionContainer { Line(I.Fingerprint, ui("会话 ID"), a.id) }
                if (m.daemon != null)
                    Line(I.Refresh, ui("刷新会话")) {
                        close()
                        m.agentAction("refresh_agent_request")
                    }
            }
    }
}

@Composable
private fun Approval(m: PaseoModel, req: Json, draft: QuestionDraft, reviewing: Boolean = false) {
    val submitting = m.pendingApproval(req)
    if (submitting != null) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Spinner(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(ui("正在提交「{0}」…", submitting), Modifier.padding(start = 10.dp))
        }
        return
    }
    if (draft.simple) {
        QuestionCard(req, draft, m.daemon != null, reviewing) { m.permission(req, it) }
        return
    }
    val input = req.obj("input")
    val questions = draft.questions
    val preview = remember(req) { approvalPreview(req) }
    var details by remember(req.id) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth()
            .background(palette.primaryContainer, com.itos.coui.shape.CouiShape(23.dp))
            .padding(17.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(I.VerifiedUser, null, tint = accent)
            Text(
                preview.title,
                Modifier.padding(start = 10.dp),
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (preview.description.isNotBlank()) {
            SelectionContainer {
                Text(
                    preview.description, Modifier.padding(top = 10.dp),
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (preview.commands.isNotEmpty() || preview.fields.isNotEmpty()) {
            Panel(Modifier.padding(top = 12.dp)) {
                preview.commands.forEach { ApprovalValue(ui("命令预览"), it.approvalExcerpt(), 6) }
                preview.fields.forEach { (label, value) -> ApprovalValue(label, value, 3) }
            }
        }
        questions.indices.forEach { i -> ApprovalQuestion(draft, i) }
        LinkButton(onClick = { details = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Icon(I.DataObject, null, Modifier.size(18.dp), tint = accent)
            Text(ui("查看完整请求"), Modifier.padding(start = 7.dp), color = accent)
        }
        if (details) ApprovalSource(req, preview.commands) { details = false }
        val actions =
            req.rows("actions").ifEmpty {
                listOf(
                    json(
                        "behavior" to "allow",
                        "label" to if (questions.isEmpty()) ui("允许一次") else ui("提交回答"),
                    ),
                    json("behavior" to "deny", "label" to ui("拒绝")),
                )
            }
        actions.forEach { action ->
            val allow = action.str("behavior") == "allow"
            val enabled =
                m.daemon != null &&
                    (!allow || questions.indices.all { draft[it].options.text.isNotBlank() })
            val answer = {
                val updated =
                    if (questions.isNotEmpty() && allow)
                        Json(input.toString()).put("answers", draft.approvalAnswers())
                    else null
                m.permission(
                    req,
                    json(
                        "behavior" to action.str("behavior"),
                        "selectedActionId" to action.id.ifBlank { null },
                        "updatedInput" to updated,
                    ),
                )
            }
            val danger = !allow || action.str("variant") == "danger"
            if (!danger && action.str("variant") != "secondary")
                Cta(action.str("label"), enabled, Modifier.padding(top = 6.dp), answer)
            else {
                LinkButton(answer, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) {
                    Text(action.str("label"), color = if (!enabled) muted else if (danger) palette.error else accent)
                }
            }
        }
    }
}

@Composable
private fun ApprovalValue(label: String, value: String, lines: Int) {
    Column(Modifier.padding(horizontal = 14.dp, vertical = 7.dp)) {
        Hint(label)
        SelectionContainer {
            Text(
                value, color = ink, fontSize = 14.sp, lineHeight = 20.sp,
                fontFamily = FontFamily.Monospace, maxLines = lines, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ApprovalSource(request: Json, commands: List<String>, close: () -> Unit) {
    PaseoSheet(close, ui("完整请求")) {
        // Render the exact command separately from JSON escapes. Large patches and
        // long individual lines share the same bounded layout as the code viewer.
        val sections by produceState<List<Pair<String, BlockLines>>>(emptyList(), request) {
            value = withContext(Dispatchers.Default) {
                commands.map { ui("命令") to BlockLines(it, splitLong = true) } +
                    ("JSON" to BlockLines(request.toString(2), splitLong = true))
            }
        }
        if (sections.isEmpty()) BusyLine(Modifier.fillMaxWidth())
        else SelectionContainer {
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 540.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                sections.forEach { (label, lines) ->
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                            val copy = rememberBlockCopy(lines.source)
                            Action(I.ContentCopy, ui("复制原文")) { copy(BlockCopyFormat.Markdown) }
                        }
                    }
                    items(lines.count) { index ->
                        Text(
                            lines.text(index), fontFamily = FontFamily.Monospace,
                            fontSize = 14.sp, lineHeight = 21.sp, color = ink,
                        )
                    }
                }
            }
        }
    }
}
