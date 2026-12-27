package com.kevinzonda.paseo

import androidx.compose.animation.*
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
    // connection invalidates them without fetching another copy of the diff.
    val summary = remember(m.daemon, m.space, m.workspaceId, a.id, change, a.busy) {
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
    val approvals = if (connected) a.rows("pendingPermissions") else emptyList()
    val review = m.notices.reviewFor(a)
    if (review.isNotEmpty()) {
        val req = approvals.firstOrNull { it.id == review }
        if (req != null) Sheet(ui("核对请求"), m.notices::finishReview) {
            Column(Modifier.padding(12.dp)) {
                Approval(m, req)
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
    var dockHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val motion = LocalMotion.current
    var chipHeight by remember { mutableIntStateOf(0) }
    val chipDp =
        if (chipHeight == 0) 0.dp
        else with(density) { chipHeight.toDp() }.coerceAtLeast(38.dp) + 10.dp
    val dockDp = with(density) { dockHeight.toDp() }.coerceAtLeast(142.dp)
    val top = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    val menu = remember { mutableStateOf("") }
    val bottom by remember {
        derivedStateOf {
            list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < 24
        }
    }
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
    val rows = remember(m.entries) { streamRows(m.entries).asReversed() }
    val tailAnchor = !m.older && rows.lastOrNull()?.hasDisclosure == true
    val spacing = 14.dp
    val topPadding = top + 82.dp - (if (tailAnchor) spacing else 0.dp)
    // The inline compaction marker already conveys activity. Keep list offsets in sync.
    val compacting = remember(rows) { rows.any { it.pendingCompaction } }
    val running = connected && a.busy && approvals.isEmpty() && !compacting
    var streamTarget by remember { mutableStateOf("") }
    var following by rememberSaveable {
        mutableStateOf(
            list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
        )
    }
    val pendingSpot = m.restoreSpot
    LaunchedEffect(pendingSpot, rows.size, approvals.size, running) {
        val spot = pendingSpot ?: return@LaunchedEffect
        if (rows.isEmpty()) return@LaunchedEffect
        val index = rows.indexOfFirst { it.containsId(spot.row) }
        if (index >= 0 && m.jumpTo.isEmpty()) {
            following = false
            // A freshly composed list may still have the empty placeholder's item count.
            // Wait for the hydrated rows before restoring the stable anchor and offset.
            snapshotFlow { list.layoutInfo.totalItemsCount }.first { it >= rows.size }
            list.scrollToItem(index + approvals.size + if (running) 1 else 0, spot.offset)
            following = false
        }
        if (m.restoreSpot == spot) m.restoreSpot = null
    }
    fun saveReadingPosition(atEnd: Boolean) {
        if (m.page != Page.Chat || origin != m.active?.uid || m.restoreSpot != null) return
        val id = list.layoutInfo.visibleItemsInfo
            .firstOrNull { it.index == list.firstVisibleItemIndex }?.key as? String
        if (atEnd) m.savePosition(a.id, null)
        else if (id != null && m.entries.any { it.id == id })
            m.savePosition(a.id, ReadingSpot(id, list.firstVisibleItemScrollOffset))
    }
    val pin = rememberTranscriptPin(list) {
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
    LaunchedEffect(rows.firstOrNull()?.id, running, approvals.size) {
        if (following && m.restoreSpot == null && !list.isScrollInProgress && rows.isNotEmpty())
            list.requestScrollToItem(0)
    }
    LaunchedEffect(m.jumpTo) {
        val target = m.jumpTo
        if (target != "") {
            streamTarget = target
            val index = rows.indexOfFirst { it.containsId(target) }
            val extra = approvals.size + if (running) 1 else 0
            if (index >= 0) {
                following = false
                list.scrollToItem(index + extra)
            }
            m.jumpTo = ""
        }
    }
    TranscriptBox(
        Modifier.fillMaxSize().background(if (LocalDark.current) palette.background else palette.surface),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(Modifier.widthIn(max = 726.dp).fillMaxSize().imePadding()) {
            Box(
                Modifier.fillMaxSize()
                    .couiBackdrop(backdrop)
                    .background(if (LocalDark.current) palette.background else palette.surface)
            ) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = list,
                    reverseLayout = true,
                    contentPadding =
                        PaddingValues(18.dp, topPadding, 18.dp, dockDp + chipDp + 12.dp),
                    verticalArrangement = Arrangement.spacedBy(spacing, Alignment.Top),
                ) {
                    approvals.filterNot { it.id == review }.forEach { req ->
                        item("permission:" + req.id) { Approval(m, req) }
                    }
                    if (running)
                        item("running") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Spinner(
                                    Modifier.size(15.dp),
                                    strokeWidth = 2.dp,
                                )
                                Hint(ui("正在处理…"), Modifier.padding(start = 9.dp))
                            }
                        }
                    items(rows, key = { it.id }, contentType = { it.type }) {
                        Column {
                            StreamMessage(
                                m,
                                it,
                                onSubagent = { row -> m.subagents.openLaunch(row) },
                                highlight = streamTarget,
                                listState = list,
                                pin = pin,
                            )
                            if (connected && changesRow != null && it.containsId(changesRow)) {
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
                                    if (!connected) ui("更早的消息需联网加载")
                                    else if (m.paging) ui("正在加载…") else ui("加载更早的消息")
                                )
                            }
                        }
                }
                if (m.loading && rows.isEmpty())
                    Spinner(Modifier.align(Alignment.Center))
                if (!m.loading && rows.isEmpty() && !running && approvals.isEmpty())
                    Box(Modifier.align(Alignment.Center)) {
                        if (!connected)
                            Empty(
                                I.CloudOff,
                                if (m.messageTime == 0L) ui("尚未缓存此会话") else ui("暂无消息"),
                                ui("恢复连接后自动同步，草稿会保存在本机。"),
                            )
                        else Empty(I.ChatBubbleOutline, ui("开始对话"))
                    }
            }
            val bg = if (LocalDark.current) palette.background else palette.surface
            Box(
                Modifier.fillMaxWidth()
                    .height(top + 85.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to bg,
                            .56f to bg,
                            .77f to bg.copy(alpha = .58f),
                            1f to bg.copy(alpha = 0f),
                        )
                    )
            )
            Box(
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
                ChatIsland(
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
            AnimatedVisibility(
                !bottom,
                Modifier.align(Alignment.BottomCenter).padding(bottom = dockDp + 12.dp),
                enter =
                    if (motion)
                        fadeIn() + scaleIn(initialScale = .76f) + slideInVertically { it / 3 }
                    else EnterTransition.None,
                exit =
                    if (motion) fadeOut() + scaleOut(targetScale = .8f)
                    else ExitTransition.None,
            ) {
                Action(
                    I.ArrowDownward,
                    ui("回到底部"),
                    Modifier.size(46.dp).glass(backdrop, 23.dp, m.glass),
                ) {
                    scope.launch {
                        if (motion) list.animateScrollToItem(0) else list.scrollToItem(0)
                    }
                }
            }
            Row(
                Modifier.align(Alignment.BottomStart)
                    .padding(start = 16.dp, end = 80.dp, bottom = dockDp + 12.dp)
                    .onSizeChanged { chipHeight = it.height }
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SubagentDock(m, a, backdrop)
                AgentTaskTracks(m, a, backdrop, menu)
            }
            Composer(
                m,
                a,
                backdrop,
                Modifier.align(Alignment.BottomCenter).keepPanelStill().onSizeChanged { dockHeight = it.height },
            ) {
                following = true
                scope.launch { list.scrollToItem(0) }
            }
        }
    }
    ChatMenus(m, a, menu)
}

@Composable
fun ChatMenus(m: PaseoModel, a: Json, menu: MutableState<String>) {
    val close = { menu.value = "" }
    if (m.daemon == null && menu.value != "info") {
        if (menu.value.isNotBlank())
            Sheet(ui("离线浏览"), close) {
                Line(I.Search, ui("查找消息")) {
                    close()
                    m.navigate(Page.Search)
                }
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
            }
        "queue" -> QueueSheet(m, a.id, close)
        "rename" ->
            Prompt(ui("重命名"), a.title, close = close) {
                m.agentAction("update_agent_request", json("name" to it))
            }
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
private fun QueueSheet(m: PaseoModel, id: String, close: () -> Unit) {
    val client = m.daemon ?: return
    val route = Conversation(client.host.uid, m.workspaceId, id)
    val draft = remember(route) { m.queueDraft(route) }
    fun current() = m.daemon === client && m.agentId == id && m.workspaceId == route.workspace
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember(client, route) { mutableStateOf(false) }
    var selected by remember(client, route) { mutableStateOf<Pair<String, String>?>(null) }
    var problem by remember(client, route) { mutableStateOf("") }
    val locked = busy || draft.withdrawing
    Sheet(ui("消息队列"), close) {
        if (m.info.obj("features").opt("agentMessageQueue") != true) {
            Hint(ui("当前主机不支持消息队列"), Modifier.padding(18.dp))
            return@Sheet
        }
        if (problem.isNotBlank()) Text(problem, Modifier.padding(18.dp), color = palette.error)
        Request(
            m,
            client,
            route,
            refresh,
            load = { it.rpc("agent.queue.sync.request", json("args" to json("agentId" to id))) },
        ) { p ->
            val items = p.obj("snapshot").rows("items").map { it.obj("value") }
            if (items.isEmpty()) Empty(I.DoneAll, ui("没有排队中的消息"))
            items.forEach { msg ->
                val available = !locked && msg.str("state") == "queued"
                SelectionContainer {
                    Text(
                        msg.str("text", ui("附件")),
                        Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
                val details = listOfNotNull(
                    msg.rows("attachments").size.takeIf { it > 0 }?.let { ui("{0} 个附件", it) },
                    msg.optJSONObject("providerSwitch")?.let { ui("切换至 ") + it.str("provider") },
                    if (msg.str("state") == "dispatching") ui("正在发送") else null,
                )
                if (details.isNotEmpty()) Hint(details.joinToString(" · "), Modifier.padding(horizontal = 20.dp))
                Row(Modifier.padding(horizontal = 12.dp)) {
                    LinkButton(enabled = available, onClick = { selected = msg.id to "promote" }) {
                        Text(ui("立即发送"))
                    }
                    LinkButton(enabled = available && !m.loading && !m.sending && !m.uploading,
                        onClick = { selected = msg.id to "edit" }) { Text(ui("编辑")) }
                    LinkButton(enabled = available, onClick = { selected = msg.id to "withdraw" }) {
                        Text(ui("撤回"), color = palette.error)
                    }
                }
            }
        }
        Line(I.Refresh, ui("刷新队列")) { problem = ""; refresh++ }
    }
    selected?.let { (message, op) ->
        val push = op == "promote"
        val edit = op == "edit"
        Confirm(
            if (edit) ui("取回编辑？") else if (push) ui("立即发送？") else ui("撤回消息？"),
            if (edit) ui("撤回后可在输入框修改并重新发送。") else if (push) ui("会中断当前任务。") else ui("这条消息将从队列中移除。"),
            { selected = null },
        ) {
            if (busy || draft.withdrawing || !current()) return@Confirm
            if (edit) {
                if (m.loading || m.sending || m.uploading || !draft.empty() || draft.recovered != null) {
                    problem = ui("请先处理当前草稿、附件或暂选的提供方。尚未请求撤回。")
                    return@Confirm
                }
                draft.withdrawing = true
            }
            problem = ""
            busy = true
            m.act {
                try {
                    val p =
                        client
                            .rpc(
                                if (push) "agent.queue.promote.request" else "agent.queue.withdraw.request",
                                json(
                                    "agentId" to id,
                                    "messageId" to message,
                                    "activeTurnBehavior" to if (push) "interrupt" else null,
                                ),
                            )
                    if (m.daemon !== client) return@act
                    if (edit) {
                        draft.receive(p, id, message)
                        if (current()) close()
                    } else check(p.optBoolean(if (push) "promoted" else "withdrawn")) { ui("消息已不在队列中") }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (current()) {
                        problem = e.message?.take(260) ?: ui("队列操作失败")
                        m.report(e)
                    }
                } finally {
                    if (edit) draft.withdrawing = false
                    busy = false
                    refresh++
                }
            }
        }
    }
}

@Composable
fun Approval(m: PaseoModel, req: Json) {
    val input = req.obj("input")
    val questions = input.rows("questions")
    val answers = remember(req.id) { mutableStateMapOf<String, String>() }
    var pending by remember { mutableStateOf(false) }
    LaunchedEffect(pending) {
        if (pending) {
            delay(3000)
            pending = false
        }
    }
    Column(
        Modifier.fillMaxWidth()
            .background(palette.primaryContainer, RoundedCornerShape(23.dp))
            .padding(17.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(I.VerifiedUser, null, tint = accent)
            Text(
                req.str("title", req.str("name", ui("需要确认"))),
                Modifier.padding(start = 10.dp),
                fontWeight = FontWeight.SemiBold,
            )
        }
        val detail = req.obj("detail")
        if (questions.isEmpty()) {
            val info =
                listOfNotNull(
                        req.str("description"),
                        detail.str("command"),
                        input.takeIf { it.length() > 0 }?.toString(2),
                    )
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString("\n")
                    .ifBlank { detail.toString(2) }
            SelectionContainer {
                Text(
                    info,
                    Modifier.padding(vertical = 12.dp),
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        questions.forEach { q ->
            val key = q.str("header", q.str("question", q.id))
            Text(q.str("question", key), Modifier.padding(vertical = 10.dp))
            q.rows("options").forEach { opt ->
                val label = opt.str("label")
                val selected = label in answers[key].orEmpty().split(", ")
                Line(
                    if (selected) I.CheckCircle else I.RadioButtonUnchecked,
                    label,
                    opt.str("description"),
                ) {
                    answers[key] =
                        if (q.optBoolean("multiSelect")) {
                            val set =
                                answers[key]
                                    .orEmpty()
                                    .split(", ")
                                    .filter { it.isNotBlank() }
                                    .toMutableSet()
                            if (selected) set.remove(label) else set.add(label)
                            set.joinToString(", ")
                        } else label
                }
            }
            Field(answers[key].orEmpty(), ui("输入回答")) { answers[key] = it }
        }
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
                !pending &&
                    (!allow ||
                        questions.all {
                            !answers[it.str("header", it.str("question", it.id))].isNullOrBlank()
                        })
            val answer = {
                pending = true
                val updated =
                    if (questions.isNotEmpty() && allow)
                        Json(input.toString()).put("answers", Json(answers.toMap()))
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
            if (allow) Cta(action.str("label"), enabled, Modifier.padding(top = 6.dp), answer)
            else
                LinkButton(answer, Modifier.fillMaxWidth(), enabled = enabled) {
                    Text(action.str("label"), color = palette.error)
                }
        }
    }
}
