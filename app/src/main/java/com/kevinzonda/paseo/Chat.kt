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
    val drawer = rememberSidePanel()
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
    val drafts = approvals.associate { req ->
        req.id to key(req.id) {
            remember(req.obj("input").optJSONArray("questions")?.toString()) {
                req.formQuestions().takeIf { it.isNotEmpty() }?.let(::QuestionDraft)
            }
        }
    }
    val review = m.notices.reviewFor(a)
    val inlineApprovals = approvals.filterNot { it.id == review }
    if (review.isNotEmpty()) {
        val req = approvals.firstOrNull { it.id == review }
        if (req != null) Sheet(ui("核对请求"), m.notices::finishReview) {
            Column(Modifier.padding(12.dp)) {
                Approval(m, req, drafts[req.id], reviewing = true)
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
    val pendingQuestions = drafts.filterValues { it != null }.keys
    val turns = rememberTurnExpansion(a.id)
    val inspector = rememberToolInspector(a.id)
    val rows = remember(m.entries, pendingQuestions, m.chatDisplay, a.busy, turns.keys, m.older, inspector.visibleCallId) {
        streamRows(
            m.entries, m.chatDisplay, a.busy, turns.keys, m.older, setOfNotNull(inspector.visibleCallId),
        ).asReversed().let { all ->
            if (pendingQuestions.isEmpty()) all else all.filterNot { row ->
                val entry = row.entries.first()
                entry.isQuestionCall && ("permission-${entry.callId}" in pendingQuestions ||
                    entry.callId in pendingQuestions)
            }
        }
    }
    val tailAnchor = !m.older && rows.lastOrNull()?.needsTopAnchor == true
    // The inline compaction marker already conveys activity. Keep list offsets in sync.
    val compacting = remember(rows) { rows.any { it.pendingCompaction } }
    val loadingHistory = m.loading && rows.isEmpty() && approvals.isEmpty()
    val running = !loadingHistory && a.busy && approvals.isEmpty() && !compacting
    val leadingItems = inlineApprovals.size + if (running) 1 else 0
    var streamTarget by remember { mutableStateOf("") }
    var following by rememberSaveable {
        mutableStateOf(
            list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
        )
    }
    val pendingSpot = m.restoreSpot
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
            list.scrollToItem(index + leadingItems, spot.offset)
            following = false
        }
        if (m.restoreSpot == spot) m.restoreSpot = null
    }
    fun saveReadingPosition(atEnd: Boolean) {
        if (m.page != Page.Chat || origin != m.active?.uid || m.restoreSpot != null) return
        val id = list.layoutInfo.visibleItemsInfo
            .firstOrNull { it.index == list.firstVisibleItemIndex }?.key as? String
        if (atEnd) m.savePosition(a.id, null)
        else if (id != null && (id.startsWith("turn-summary:") || m.entries.any { it.id == id }))
            m.savePosition(a.id, ReadingSpot(id, list.firstVisibleItemScrollOffset))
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
                if (origin != m.active?.uid || m.restoreSpot != null) return@collect
                if (moving) moved = true
                if (moved) following = atEnd
                if (!moving && moved && m.page == Page.Chat) {
                    moved = false
                    saveReadingPosition(atEnd)
                }
            }
    }
    LaunchedEffect(rows.firstOrNull()?.id, running, leadingItems) {
        if (following && m.restoreSpot == null && !list.isScrollInProgress && rows.isNotEmpty())
            list.requestScrollToItem(0)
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
                inspector.reveal(rows, target)
            }
            m.jumpTo = ""
        }
    }
    ToolTranscriptBox(
        Modifier.fillMaxSize().background(if (LocalDark.current) palette.background else palette.surface),
        rows, connected, inspector, m.subagents::openLaunch,
        contentAlignment = Alignment.TopCenter,
    ) {
        BoxWithConstraints(Modifier.widthIn(max = 726.dp).fillMaxSize().imePadding()) {
            val viewport = chatViewport(maxHeight)
            val singleRow = viewport.singleRow
            var dockHeight by remember(singleRow) { mutableIntStateOf(0) }
            val dockDp = viewport.dock(with(density) { dockHeight.toDp() })
            val spacing = if (singleRow) 6.dp else 14.dp
            // In the keyboard strip, clip the list to the space between system
            // icons and the editor. Keep the same reverse list and reading anchor.
            val padding = if (singleRow) PaddingValues(18.dp, 2.dp, 18.dp, 5.dp)
                else PaddingValues(18.dp, viewport.header - (if (tailAnchor) spacing else 0.dp),
                    18.dp, dockDp + chipDp + 12.dp)
            Box(
                Modifier.fillMaxSize()
                    .couiBackdrop(backdrop)
                    .background(if (LocalDark.current) palette.background else palette.surface)
                    .then(if (singleRow) Modifier.padding(top = viewport.status, bottom = dockDp)
                        .clipToBounds() else Modifier)
            ) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = list,
                    reverseLayout = true,
                    contentPadding = padding,
                    verticalArrangement = Arrangement.spacedBy(spacing, Alignment.Top),
                ) {
                    inlineApprovals.forEach { req ->
                        item("permission:" + req.id) { Approval(m, req, drafts[req.id]) }
                    }
                    if (running)
                        item("running") {
                            if (!singleRow) Row(verticalAlignment = Alignment.CenterVertically) {
                                StatusDot("running", size = 15.dp, animate = connected)
                                Hint(ui("正在处理…"), Modifier.padding(start = 9.dp))
                            }
                        }
                                toggleTurn = toggleTurn,
                    items(rows, key = { it.id }, contentType = { it.type }) {
                        val enter = if (it.id == tail) arrival else null
                        Column(if (enter == null) Modifier else Modifier.graphicsLayer {
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                            alpha = .3f + .7f * enter.value
                            translationY = (1f - enter.value) * 7.dp.toPx()
                        }) {
                            StreamMessage(
                                m,
                                it,
                                onSubagent = { row -> m.subagents.openLaunch(row) },
                                highlight = streamTarget,
                                listState = list,
                                pin = pin,
                                compact = singleRow,
                            )
                            if (!singleRow && !m.rich.refused && changesRow != null && it.containsId(changesRow)) {
                                WorkspaceChangesChip(summary.value, ::reviewChanges)
                            }
                        }
                    }
                    if (tailAnchor) item { Spacer(Modifier.height(0.dp)) }
                    if (m.older)
                        item("more") {
                            LinkButton(
                                onClick = { m.more() },
                                enabled = connected && !m.paging,
                                modifier = Modifier.fillMaxWidth(),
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
            val bg = if (LocalDark.current) palette.background else palette.surface
            if (singleRow && list.canScrollForward) {
                // Fade only the clipped leading edge, leaving the last full line legible.
                val fade = ((viewport.usable - dockDp) / 3).coerceIn(0.dp, 12.dp)
                Box(Modifier.fillMaxWidth().padding(top = viewport.status).height(fade)
                    .background(Brush.verticalGradient(listOf(bg, bg.copy(alpha = 0f)))))
            }
            if (!singleRow) Box(
                Modifier.fillMaxWidth()
                    .height(viewport.header + 3.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to bg,
                            .56f to bg,
                            .77f to bg.copy(alpha = .58f),
                            1f to bg.copy(alpha = 0f),
                        )
                    )
            )
            if (!singleRow) Box(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(dockDp + 14.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(bg.copy(alpha = 0f), bg.copy(alpha = .76f), bg, bg)
                        )
                    )
            )
            NavigationTabs(m) { count, openTabs ->
                if (!singleRow) ChatIsland(
                    m, a, backdrop, progress,
                    { scope.launch { drawer.open() } }, openTabs, count,
                ) {
                    val showingFiles = drawer.target == PanelSide.Files
                    Action(
                        I.ViewSidebar, ui("文件与改动"), Modifier.size(48.dp),
                        tint = if (showingFiles) accent else ink,
                    ) {
                        scope.launch { if (showingFiles) drawer.close() else drawer.files() }
                    }
                    Action(I.MoreHoriz, ui("更多操作"), Modifier.size(48.dp)) { menu.value = "more" }
                }
            }
            // Leave the middle of the dock free for horizontally scrolling task chips.
            val arrowBias by animateFloatAsState(
                if (chipHeight > 0) 1f else 0f,
                tween(if (motion) PaseoMotion.Move else 0),
                label = "Scroll button position",
            )
            fun jumpToBottom() {
                scope.launch {
                    if (motion) list.animateScrollToItem(0) else list.scrollToItem(0)
                }
            }
            if (!singleRow) JumpToLatestButton(
                onClick = if (bottom) null else ::jumpToBottom,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = dockDp + 12.dp)
                    .wrapContentWidth(BiasAlignment.Horizontal(arrowBias)),
                backdrop = backdrop,
                glass = m.glass,
            )
            // Keep task subscriptions and their sheets mounted while typing.
            Row(
                Modifier.align(Alignment.BottomStart)
                    .then(if (singleRow) Modifier.height(0.dp).clipToBounds().clearAndSetSemantics {}
                        else Modifier)
                    .padding(end = 64.dp, bottom = dockDp + 12.dp)
                    .onSizeChanged { chipHeight = it.height },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QueueDock(m, queue, backdrop) { menu.value = "queue" }
                TaskDockRow {
                    SubagentDock(m, a, backdrop)
                    AgentTaskTracks(m, a, backdrop, menu)
                }
            }
            Composer(
                m,
                queue,
                a,
                backdrop,
                Modifier.align(Alignment.BottomCenter).keepPanelStill().onSizeChanged { dockHeight = it.height },
                viewport,
                jump = if (singleRow && !bottom) ::jumpToBottom else null,
            ) {
                following = true
                scope.launch { list.scrollToItem(0) }
            }
        }
    }
    ChatMenus(m, a, menu, queue)
}

@Composable
private fun ChatMenus(m: PaseoModel, a: Json, menu: MutableState<String>, queue: LiveQueue) {
    val close = { menu.value = "" }
    if (m.daemon == null && menu.value != "info" && menu.value != "queue") {
        if (menu.value.isNotBlank())
            Sheet(ui("会话操作"), close) {
                Line(I.Search, ui("查找消息")) {
                    close()
                    m.navigate(Page.Search)
                }
                Line(I.AccountTree, ui("子代理")) {
                    close()
                    m.subagents.showList()
                }
                Line(I.Queue, ui("消息队列")) { menu.value = "queue" }
                Line(I.Info, ui("会话详情")) { menu.value = "info" }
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
                Line(I.AccountTree, ui("子代理")) {
                    close()
                    m.subagents.showList()
                }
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
            Confirm(ui("归档会话？"), a.title, close, ui("归档")) { m.agentAction("archive_agent_request") }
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
                            ui("  ·  输出 ") +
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
private fun Approval(m: PaseoModel, req: Json, draft: QuestionDraft?, reviewing: Boolean = false) {
    if (draft != null) {
        LaunchedEffect(draft, draft.pending) {
            if (draft.pending) {
                delay(3000)
                draft.pending = false
            }
        }
        QuestionCard(req, draft, m.daemon != null, reviewing) { m.permission(req, it) }
        return
    }
    val input = req.obj("input")
    val questions = input.rows("questions")
    val preview = remember(req) { approvalPreview(req) }
    val answers = remember(req.id) { mutableStateMapOf<String, ApprovalAnswer>() }
    var pending by remember(req.id) { mutableStateOf(false) }
    var details by remember(req.id) { mutableStateOf(false) }
    LaunchedEffect(req.id, pending) {
        if (pending) {
            delay(3000)
            pending = false
        }
    }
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
        questions.forEach { q ->
            val key = q.str("header", q.str("question", q.id))
            val multiple = q.optBoolean("multiSelect")
            val options = q.rows("options")
            val answer = answers[key] ?: ApprovalAnswer("")
            Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(q.str("question", key), Modifier.weight(1f).padding(end = 8.dp))
                if (options.isNotEmpty()) Tag(if (multiple) ui("多选") else ui("单选"))
            }
            if (options.isNotEmpty()) Panel(Modifier.padding(bottom = 8.dp)) {
                ChoiceGroup(multiple) {
                    options.forEach { opt ->
                        val label = opt.str("label")
                        ChoiceRow(label, answer.selected(label, multiple), opt.str("description"), multiple) {
                            answers[key] = (answers[key] ?: answer).choose(label, multiple)
                        }
                    }
                }
            }
            Field(answer.text, ui("输入回答")) { answers[key] = ApprovalAnswer.typed(it, options) }
        }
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
                m.daemon != null && !pending &&
                    (!allow ||
                        questions.all {
                            !answers[it.str("header", it.str("question", it.id))]?.text.isNullOrBlank()
                        })
            val answer = {
                pending = true
                val updated =
                    if (questions.isNotEmpty() && allow)
                        Json(input.toString()).put("answers", Json(answers.mapValues { it.value.text }))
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
