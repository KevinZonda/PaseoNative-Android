package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.Composer
import com.kevinzonda.paseo.feature.composer.LocalMessage
import com.kevinzonda.paseo.feature.composer.QueueDock
import com.kevinzonda.paseo.feature.composer.rememberLiveQueue
import com.kevinzonda.paseo.feature.files.ExplorerTab
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import com.kevinzonda.paseo.feature.git.WorkspaceChangesChip
import com.kevinzonda.paseo.feature.git.workspaceLineSummary
import com.kevinzonda.paseo.feature.media.ImageHistory
import com.kevinzonda.paseo.feature.media.LocalImageHistory
import com.kevinzonda.paseo.feature.subagent.SubagentDock
import com.kevinzonda.paseo.navigation.*
import com.kevinzonda.paseo.ui.MotionFrameRate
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
    val owner = m.active?.uid to a.id
    val drawer = rememberSidePanel(m.tabletWorkspace, owner)
    val split = LocalWorkspaceLayout.current.split
    val scope = rememberCoroutineScope()
    val filter = LocalSessionFilter.current
    SidePanel(
        prepareSessions = { prepareDrawerDirectory(m, filter.value) },
        drawerContent = {
            NavigationDrawerContent(m) {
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
                WorkspaceDrawer(m) { scope.launch { drawer.close() } }
            }
        },
    ) {
        key(m.active?.uid, a.id) {
            if (split) BackPane(enabled = m.page == Page.Chat, close = m::back) {
                Conversation(m, a, drawer)
            } else Conversation(m, a, drawer)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Conversation(
    m: PaseoModel,
    a: Json,
    drawer: SidePanelState,
) {
    val scope = rememberCoroutineScope()
    val connected = m.daemon != null
    val approvals = rememberChatApprovals(
        a, m.activeSession?.questionDrafts ?: return, connected, m.approvalActions,
        m.notices.reviewFor(a), m.notices::finishReview,
    )
    val inlineApprovals = approvals.inlineRequests
    fun reviewChanges() {
        val owner = WorkspaceKey(m.active?.uid.orEmpty(), m.workspaceId, m.space?.cwd ?: a.cwd)
        m.explorer.position(owner).tab = ExplorerTab.Changes
        scope.launch { drawer.files() }
    }
    val scroll = rememberChatScrollController(m, a.id)
    val list = scroll.list
    MotionFrameRate { list.isScrollInProgress }
    val backdrop = rememberCouiBackdrop()
    val density = LocalDensity.current
    val motion = LocalMotion.current
    val chipHeight = remember { mutableIntStateOf(0) }
    val queue = rememberLiveQueue(m, a.id)
    val menu = remember { mutableStateOf<ChatPanel?>(null) }
    val progress = scroll.rememberHeaderProgress()
    val islandVisible by remember(progress) { derivedStateOf { progress.value > 0f } }
    val visit = LocalTabletPanels.current?.visit
    val turns = rememberTurnExpansion(a.id, visit?.turns.orEmpty())
    if (visit != null) SideEffect { visit.turns = turns.keys }
    val inspector = rememberToolInspector(a.id)
    val route = Conversation(m.active?.uid.orEmpty(), m.workspaceId, a.id)
    val draft = remember(m, route) { m.queueDraft(route) }
    val pendingRetry = remember(draft) { mutableStateOf<LocalMessage?>(null) }
    val transcript = rememberTranscript(
        m.entries, a, m.timelineEpoch, m.chatDisplay, m.older, turns, inspector.visibleCallId,
        approvals.pendingQuestions, draft,
    )
    val rows = transcript.rows
    val tailAnchor = !m.older && rows.lastOrNull()?.needsTopAnchor == true
    val activity = transcript.activity(m.loading, a.busy, approvals.empty)
    val running = activity == TranscriptActivity.Running
    val leadingItems = inlineApprovals.size + if (running) 1 else 0
    val tail = rows.firstOrNull()?.id
    val arrival = scroll.rememberArrival(rows)
    scroll.TrackPosition(rows, turns, leadingItems, running)
    val reasoningHit = scroll.rememberSearchHit(rows, turns, inspector, leadingItems)
    val pin = rememberTranscriptPin(list, scroll::onPlaced)
    val toggleTurn = rememberTurnToggle(list, turns, rows, leadingItems, scroll::onPlaced)
    fun jumpToBottom() {
        scope.launch { scroll.jumpToBottom(motion) }
    }
    val panels = LocalTabletPanels.current
    fun openSubagent(row: Entry) {
        m.subagents.openLaunch(row)
        panels?.show(TabletPaneKind.Agents)
    }
    val ime = WindowInsets.ime
    val canvas = if (LocalDark.current) palette.background else palette.surface
    ToolTranscriptBox(
        // The transcript already paints the entire pane unless keyboard insets
        // leave a strip or side gutters outside its sampled bounds.
        Modifier.fillMaxSize().drawBehind { if (ime.getBottom(this) > 0) drawRect(canvas) },
        rows, connected, inspector, ::openSubagent, m.subagents,
        contentAlignment = Alignment.TopCenter,
    ) {
        PrefetchTranscriptMarkdown(list, rows, leadingItems, transcript.tailRunning)
        ChatSurface(composer = { viewport, composer ->
            Composer(
                m,
                a,
                backdrop,
                composer,
                viewport,
                jump = if (viewport.singleRow && !scroll.bottom) ::jumpToBottom else null,
                pendingCount = inlineApprovals.size,
                pendingRetry = pendingRetry,
                messageStarted = scroll::messageStarted,
            )
        }) { viewport, dockDp ->
            val singleRow = viewport.singleRow
            val spacing = if (singleRow) 6.dp else 14.dp
            // Only the transcript slot needs the animated height. Keep the composer out of this read.
            val chipDp = with(density) { chipHeight.intValue.toDp() }.let { it + minOf(it, 10.dp) }
            val insets = viewport.transcriptInsets(dockDp, chipDp, panels != null)
            val padding = viewport.transcriptPadding(insets.inside, if (tailAnchor) spacing else 0.dp)
            val navigation = viewport.keyboardNavigation(dockDp, LocalWideWindow.current)
            val bands = rememberChatBands(backdrop, viewport, dockDp, chipDp, islandVisible)
            navigation.Transcript(backdrop, viewport, dockDp, singleRow && list.canScrollForward, bands) {
                val viewportModifier = if (insets.outside > 0.dp)
                    Modifier.fillMaxSize().padding(bottom = insets.outside).clipToBounds()
                else Modifier.fillMaxSize()
                LazyColumn(
                    viewportModifier.onSizeChanged(scroll::onViewportSize).then(
                        if (BuildConfig.BUILD_TYPE == "benchmark") Modifier.testTag("benchmark_chat") else Modifier
                    ),
                    state = list,
                    // Premeasure across a short prompt and keep recently read rows
                    // warm for direction changes, bounded by the viewport height.
                    cacheWindow = remember { LazyLayoutCacheWindow(aheadFraction = .45f, behindFraction = .8f) },
                    reverseLayout = true,
                    contentPadding = padding,
                    verticalArrangement = Arrangement.Top,
                ) {
                    inlineApprovals.forEach { req ->
                        item("permission:" + req.id) {
                            Column(Modifier.chatColumn().padding(top = spacing)) { ChatApproval(approvals, req) }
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
                            val anchor = it.id
                            val history = remember(m, route, anchor) {
                                ImageHistory(anchor) { if (m.openedKey == route) m.entries else emptyList() }
                            }
                            CompositionLocalProvider(
                                LocalStreamReading provides scroll.reading,
                                LocalImageHistory provides history,
                            ) {
                                StreamMessage(
                                    m,
                                    it,
                                    onSubagent = ::openSubagent,
                                    highlight = scroll.highlight,
                                    reasoningHit = if (it.id == scroll.highlight) reasoningHit else null,
                                    running = transcript.tailRunning,
                                    listState = list,
                                    pin = pin,
                                    compact = singleRow,
                                    toggleTurn = toggleTurn,
                                    messageRunning = activity == TranscriptActivity.LocalMessage && it.id == tail,
                                    retrySend = { pendingRetry.value = it.localMessage },
                                )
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
                if (activity == TranscriptActivity.Loading) Row(
                    Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spinner(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Hint(ui("正在加载…"), Modifier.padding(start = 9.dp))
                }
                if (!m.loading && rows.isEmpty() && !running && approvals.empty)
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
                m, a, viewport, bands?.header ?: backdrop, { progress.value },
                onDrawer = { scope.launch { drawer.open() } },
                onConnection = { menu.value = ChatPanel.Connection },
            ) {
                ChatFilesAction(drawer, scope)
                Action(I.MoreHoriz, ui("更多操作"), Modifier.size(48.dp)) { menu.value = ChatPanel.More }
            }
            ChatScrollDock(
                scroll, ::jumpToBottom, inlineApprovals.size, chipHeight, dockDp, singleRow, backdrop, m.glass,
            ) {
                QueueDock(m.glass, queue, backdrop) { menu.value = ChatPanel.Queue }
                TaskDockRow {
                    SubagentDock(m, a, backdrop)
                    if (!m.rich.refused && m.info.workspaceAllows("workspace.read")) {
                        key(m.workspaceId) {
                            TaskDockSlot(workspaceLineSummary(m.space)) { summary ->
                                WorkspaceChangesChip(summary, backdrop, ::reviewChanges)
                            }
                        }
                    }
                    AgentTaskTracks(m, a, backdrop, menu)
                }
            }
        }
    }
    ChatMenus(m, a, menu, queue)
}

// Crossing the live edge or measuring the jump button should invalidate the
// controls only, not the transcript slot that owns the lazy list and header.
@Composable
private fun BoxScope.ChatScrollDock(
    scroll: ChatScrollController,
    onJump: () -> Unit,
    pendingCount: Int,
    chipHeight: MutableIntState,
    dockDp: Dp,
    singleRow: Boolean,
    backdrop: CouiBackdrop,
    glass: Int,
    content: @Composable RowScope.() -> Unit,
) {
    // Leave the middle of the dock free for horizontally scrolling task chips.
    val bottom = singleRow || scroll.bottom
    var jumpWidth by remember { mutableIntStateOf(0) }
    val jumpInset = if (bottom || pendingCount == 0) 64.dp
        else with(LocalDensity.current) { maxOf(64.dp, jumpWidth.toDp() + 20.dp) }
    val arrowBias = animateFloatAsState(
        if (chipHeight.intValue > 0) 1f else 0f,
        tween(if (LocalMotion.current) PaseoMotion.Move else 0),
        label = "Scroll button position",
    )
    if (!singleRow) JumpToLatestButton(
        onClick = if (bottom) null else onJump,
        pendingCount = pendingCount,
        modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = LocalComposerWidth.current).fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = dockDp + 12.dp)
            .wrapContentWidth(rememberJumpAlignment(arrowBias))
            .onSizeChanged { jumpWidth = it.width },
        backdrop = backdrop,
        glass = glass,
    )
    // Keep task subscriptions and their sheets mounted while typing.
    Row(
        Modifier.align(Alignment.BottomCenter).widthIn(max = LocalComposerWidth.current).fillMaxWidth()
            .then(if (singleRow) Modifier.height(0.dp).clipToBounds().clearAndSetSemantics {}
                else Modifier)
            .padding(end = jumpInset, bottom = dockDp + 12.dp)
            .onSizeChanged { chipHeight.intValue = it.height },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalTaskDockVisible provides !singleRow) { content() }
    }
}
