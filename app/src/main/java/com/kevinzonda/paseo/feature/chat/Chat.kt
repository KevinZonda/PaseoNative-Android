package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.Composer
import com.kevinzonda.paseo.feature.composer.QueueDock
import com.kevinzonda.paseo.feature.composer.rememberLiveQueue
import com.kevinzonda.paseo.feature.files.ExplorerTab
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import com.kevinzonda.paseo.feature.git.WorkspaceChangeSummary
import com.kevinzonda.paseo.feature.git.WorkspaceChangesChip
import com.kevinzonda.paseo.feature.git.workspaceLineSummary
import com.kevinzonda.paseo.feature.subagent.SubagentDock
import com.kevinzonda.paseo.navigation.*
import com.kevinzonda.paseo.ui.SidePanel
import com.kevinzonda.paseo.ui.SidePanelState
import com.kevinzonda.paseo.ui.rememberSidePanel
import kotlinx.coroutines.launch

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
                ChatApproval(m, req, drafts.getValue(req.id), reviewing = true)
            }
        } else LaunchedEffect(review) { m.notices.finishReview() }
    }
    fun reviewChanges() {
        val owner = WorkspaceKey(m.active?.uid.orEmpty(), m.workspaceId, m.space?.cwd ?: a.cwd)
        m.explorer.position(owner).tab = ExplorerTab.Changes
        scope.launch { drawer.files() }
    }
    val scroll = rememberChatScrollController(m, a.id)
    val list = scroll.list
    val backdrop = rememberCouiBackdrop()
    val density = LocalDensity.current
    val motion = LocalMotion.current
    var chipHeight by remember { mutableIntStateOf(0) }
    // Use the actual animated height, including the first and last few pixels.
    val chipDp = with(density) { chipHeight.toDp() }.let { it + minOf(it, 10.dp) }
    val queue = rememberLiveQueue(m, a.id)
    val menu = remember { mutableStateOf("") }
    val bottom = scroll.bottom
    val progress by scroll.rememberHeaderProgress()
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
    val tail = rows.firstOrNull()?.id
    val arrival = scroll.rememberArrival(rows)
    scroll.TrackPosition(rows, turns, leadingItems, running)
    val reasoningHit = scroll.rememberSearchHit(rows, turns, inspector, leadingItems)
    val pin = rememberTranscriptPin(list, scroll::onPlaced)
    val toggleTurn = rememberTurnToggle(list, turns, rows, leadingItems, scroll::onPlaced)
    val sent = remember(m.daemon) { mutableStateOf<SentMessage?>(null) }
    val pendingSend = scroll.rememberPendingSend(entries, sent)
    fun jumpToBottom() {
        scope.launch { scroll.jumpToBottom(motion) }
    }
    val panels = LocalTabletPanels.current
    fun openSubagent(row: Entry) {
        m.subagents.openLaunch(row)
        panels?.show(TabletPaneKind.Agents)
    }
    val outsideInset = remember { mutableStateOf(0.dp) }
    ToolTranscriptBox(
        Modifier.fillMaxSize().background(if (LocalDark.current) palette.background else palette.surface),
        rows, connected, inspector, ::openSubagent, m.subagents,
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
                sent.value = SentMessage(key, previousUser, inset)
            }
        }) { viewport, dockDp ->
            val singleRow = viewport.singleRow
            val spacing = if (singleRow) 6.dp else 14.dp
            val insets = viewport.transcriptInsets(dockDp, chipDp, pendingSend, panels != null)
            SideEffect { outsideInset.value = insets.outside }
            val padding = viewport.transcriptPadding(insets.inside, if (tailAnchor) spacing else 0.dp)
            val navigation = viewport.keyboardNavigation(dockDp, LocalWideWindow.current)
            navigation.Transcript(backdrop, viewport, dockDp, singleRow && list.canScrollForward) {
                LazyColumn(
                    if (insets.outside > 0.dp) Modifier.fillMaxSize().padding(bottom = insets.outside).clipToBounds()
                    else Modifier.fillMaxSize(),
                    state = list,
                    reverseLayout = true,
                    contentPadding = padding,
                    verticalArrangement = Arrangement.Top,
                ) {
                    inlineApprovals.forEach { req ->
                        item("permission:" + req.id) {
                            Column(Modifier.chatColumn().padding(top = spacing)) { ChatApproval(m, req, drafts.getValue(req.id)) }
                        }
                    }
                    if (running)
                        item("running") {
                            if (!singleRow) Row(
                                Modifier.chatColumn().padding(top = spacing).heightIn(min = ReplyActionHeight - spacing),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                StatusDot("running", size = 15.dp, animate = connected)
                                Hint(ui("正在处理…"), Modifier.padding(start = 9.dp))
                            }
                        }
                    turnItems(rows, turns, spacing) {
                        val enter = if (it.id == tail) arrival else null
                        val column = if (it.type == "assistant_message" && it.turnSummary == null)
                            Modifier else Modifier.chatColumn()
                        Column(column.messageArrival(enter)) {
                            CompositionLocalProvider(LocalStreamReading provides scroll.reading) {
                                StreamMessage(
                                    m,
                                    it,
                                    onSubagent = ::openSubagent,
                                    highlight = scroll.highlight,
                                    reasoningHit = if (it.id == scroll.highlight) reasoningHit else null,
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
                                Box(Modifier.chatColumn()) { WorkspaceChangesChip(summary.value, ::reviewChanges) }
                            }
                        }
                    }
                    if (tailAnchor) item { Spacer(Modifier.height(spacing)) }
                    if (connected && m.older && !m.loading && (m.paging || m.pagingFailed))
                        item("more") {
                            Box(
                                Modifier.fillMaxWidth().padding(bottom = spacing).heightIn(min = 44.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (m.paging) Spinner(Modifier.size(18.dp), strokeWidth = 2.dp)
                                else LinkButton(onClick = { m.more(inlineErrors = true) }) {
                                    Text(ui("点按重试"))
                                }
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
            navigation.ChatHeader(
                m, a, viewport, backdrop, progress,
                onDrawer = { scope.launch { drawer.open() } },
                onConnection = { menu.value = "connection" },
            ) {
                ChatFilesAction(drawer, scope)
                Action(I.MoreHoriz, ui("更多操作"), Modifier.size(48.dp)) { menu.value = "more" }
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
                modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = LocalComposerWidth.current).fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = dockDp + 12.dp)
                    .wrapContentWidth(BiasAlignment.Horizontal(arrowBias))
                    .onSizeChanged { jumpWidth = it.width },
                backdrop = backdrop,
                glass = m.glass,
            )
            // Keep task subscriptions and their sheets mounted while typing.
            Row(
                Modifier.align(Alignment.BottomCenter).widthIn(max = LocalComposerWidth.current).fillMaxWidth()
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
