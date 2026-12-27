package com.kevinzonda.paseo

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.outlined.*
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
import androidx.compose.ui.viewinterop.AndroidView
import com.itos.coui.backdrop.*
import io.noties.markwon.Markwon
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

@Composable
fun Chat(m: PaseoModel) {
    val a = m.agent ?: return
    key(m.active?.uid, a.id) {
        val connected = m.daemon != null
        val approvals = if (connected) a.rows("pendingPermissions") else emptyList()
        val running = connected && a.busy && approvals.isEmpty()
        val drawer = rememberSidePanel()
        val scope = rememberCoroutineScope()
        val list = rememberLazyListState(m.chatPosition.first, m.chatPosition.second)
        DisposableEffect(a.id) {
            onDispose {
                if (m.agentId == a.id)
                    m.chatPosition = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
            }
        }
        val backdrop = rememberCouiBackdrop()
        var dockHeight by remember { mutableIntStateOf(0) }
        val density = LocalDensity.current
        val motion = LocalMotion.current
        var chipHeight by remember { mutableIntStateOf(0) }
        val chipDp =
            if (m.subagents.all.isEmpty()) 0.dp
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
        LaunchedEffect(list) {
            var moved = false
            snapshotFlow { list.isScrollInProgress to bottom }
                .collect { (moving, atEnd) ->
                    if (m.restoreSpot != null) return@collect
                    if (moving) moved = true
                    if (moved) following = atEnd
                    if (!moving && moved && m.page == Page.Chat) {
                        moved = false
                        val id =
                            list.layoutInfo.visibleItemsInfo
                                .firstOrNull { it.index == list.firstVisibleItemIndex }
                                ?.key as? String
                        if (atEnd) m.savePosition(a.id, null)
                        else if (id != null && m.entries.any { it.id == id })
                            m.savePosition(a.id, ReadingSpot(id, list.firstVisibleItemScrollOffset))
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
        BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
        SidePanel(
            drawerContent = {
                NavigationDrawerContent(
                    m,
                    visible = drawer.isOpen,
                ) {
                    scope.launch { drawer.close() }
                }
            },
            drawerState = drawer,
        ) {
            Box(Modifier.fillMaxSize().imePadding()) {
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
                            PaddingValues(18.dp, top + 82.dp, 18.dp, dockDp + chipDp + 12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Top),
                    ) {
                        approvals.forEach { req ->
                            item("permission:" + req.id) { Approval(m, req) }
                        }
                        if (running)
                            item("running") {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Spinner(
                                        Modifier.size(15.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Hint("正在处理…", Modifier.padding(start = 9.dp))
                                }
                            }
                        items(rows, key = { it.id }, contentType = { it.type }) {
                            StreamMessage(
                                m,
                                it,
                                onSubagent = { row -> m.subagents.openLaunch(row) },
                                highlight = streamTarget,
                                listState = list,
                            )
                        }
                        if (m.older)
                            item("more") {
                                LinkButton(
                                    onClick = { m.more() },
                                    enabled = connected && !m.paging,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        if (!connected) "更早的消息需联网加载"
                                        else if (m.paging) "正在加载…" else "加载更早的消息"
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
                                    if (m.messageTime == 0L) "尚未缓存此会话" else "暂无消息",
                                    "恢复连接后自动同步，草稿会保存在本机。",
                                )
                            else Empty(I.ChatBubbleOutline, "开始对话")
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
                val wide = LocalConfiguration.current.screenWidthDp >= 400
                ChatIsland(
                    m,
                    a,
                    backdrop,
                    progress,
                    { scope.launch { drawer.open() } },
                    { menu.value = "info" },
                ) {
                    NavigationTabs(m)
                    if (connected && wide)
                        Action(I.FolderOpen, "浏览文件", Modifier.width(40.dp)) {
                            m.navigate(Page.Files)
                        }
                    Action(I.MoreHoriz, "更多操作", Modifier.width(40.dp)) {
                        menu.value = "more"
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
                        "回到底部",
                        Modifier.size(46.dp).glass(backdrop, 23.dp, m.glass),
                    ) {
                        scope.launch {
                            if (motion) list.animateScrollToItem(0) else list.scrollToItem(0)
                        }
                    }
                }
                SubagentDock(
                    m,
                    a,
                    backdrop,
                    Modifier.align(Alignment.BottomStart)
                        .padding(start = 16.dp, bottom = dockDp + 12.dp)
                        .onSizeChanged { chipHeight = it.height },
                )
                Composer(
                    m,
                    a,
                    backdrop,
                    Modifier.align(Alignment.BottomCenter).onSizeChanged { dockHeight = it.height },
                ) {
                    following = true
                    scope.launch { list.scrollToItem(0) }
                }
            }
        }
        ChatMenus(m, a, menu)
    }
}

@Composable
fun ChatMenus(m: PaseoModel, a: Json, menu: MutableState<String>) {
    val close = { menu.value = "" }
    if (m.daemon == null && menu.value != "info") {
        if (menu.value.isNotBlank())
            Sheet("离线浏览", close) {
                Line(I.Search, "查找消息") {
                    close()
                    m.navigate(Page.Search)
                }
                Line(I.Info, "会话详情") { menu.value = "info" }
                Line(I.Settings, "设置") {
                    close()
                    m.navigate(Page.Settings)
                }
            }
        return
    }
    when (menu.value) {
        "more" ->
            Sheet("会话操作", close) {
                listOf(
                        Triple(I.EditNote, "新建会话", Page.NewChat),
                        Triple(I.Search, "查找消息", Page.Search),
                        Triple(I.Terminal, "终端", Page.Terminal),
                        Triple(I.Difference, "Git 与改动", Page.Git),
                        Triple(I.FolderOpen, "文件", Page.Files),
                        Triple(I.PlayCircleOutline, "工作区脚本", Page.Scripts),
                        Triple(I.Settings, "设置", Page.Settings),
                    )
                    .forEach { (icon, label, page) ->
                        Line(icon, label) {
                            close()
                            m.navigate(page)
                        }
                    }
                Line(I.AccountTree, "子代理") {
                    close()
                    m.subagents.showList()
                }
                Line(I.Queue, "消息队列") { menu.value = "queue" }
                Line(I.ForkRight, "从此会话派生", "将对话历史作为新会话的附件") {
                    close()
                    m.act {
                        val fork =
                            m.client().rpc("agent.fork_context.request", json("agentId" to a.id))
                        if (m.page == Page.Chat && m.agentId == a.id) {
                            m.forkContext = fork.optJSONObject("attachment") ?: error("暂无可用历史")
                            m.navigate(Page.NewChat)
                        }
                    }
                }
                Line(I.Edit, "重命名") { menu.value = "rename" }
                Line(I.Sync, "重新同步") {
                    close()
                    m.watch(a.id, true)
                    m.reloadAgent(a.id)
                }
                Line(I.Info, "会话详情") { menu.value = "info" }
                Line(I.Archive, "归档会话", color = palette.error) { menu.value = "archive" }
            }
        "queue" -> QueueSheet(m, a.id, close)
        "rename" ->
            Prompt("重命名", a.title, close = close) {
                m.agentAction("update_agent_request", json("name" to it))
            }
        "archive" ->
            Confirm("归档会话？", a.title, close, "归档") { m.agentAction("archive_agent_request") }
        "info" ->
            Sheet(a.title, close) {
                Line(I.SmartToy, "模型", a.str("model", a.str("provider")))
                Line(I.FolderOpen, "工作目录", a.cwd)
                Line(
                    I.ForkRight,
                    "分支",
                    m.space?.obj("gitRuntime")?.str("currentBranch", "—").orEmpty(),
                )
                val usage = a.obj("lastUsage")
                if (usage.length() > 0)
                    Line(
                        I.DataUsage,
                        "上轮用量",
                        "输入 " +
                            usage.optLong("inputTokens") +
                            "  ·  输出 " +
                            usage.optLong("outputTokens") +
                            " tokens",
                    )
                SelectionContainer { Line(I.Fingerprint, "会话 ID", a.id) }
                if (m.daemon != null)
                    Line(I.Refresh, "刷新会话") {
                        close()
                        m.agentAction("refresh_agent_request")
                    }
            }
    }
}

@Composable
private fun QueueSheet(m: PaseoModel, id: String, close: () -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Pair<String, String>?>(null) }
    Sheet("消息队列", close) {
        Request(
            m,
            id,
            refresh,
            load = { it.rpc("agent.queue.sync.request", json("args" to json("agentId" to id))) },
        ) { p ->
            val items = p.obj("snapshot").rows("items").map { it.obj("value") }
            if (items.isEmpty()) Empty(I.DoneAll, "没有排队中的消息")
            items.forEach { msg ->
                SelectionContainer {
                    Text(
                        msg.str("text", "附件"),
                        Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
                Row(Modifier.padding(horizontal = 12.dp)) {
                    LinkButton(enabled = !busy, onClick = { selected = msg.id to "promote" }) {
                        Text("立即发送")
                    }
                    LinkButton(enabled = !busy, onClick = { selected = msg.id to "withdraw" }) {
                        Text("撤回", color = palette.error)
                    }
                }
            }
        }
        Line(I.Refresh, "刷新队列") { refresh++ }
    }
    selected?.let { (message, op) ->
        val push = op == "promote"
        Confirm(
            if (push) "立即发送？" else "撤回消息？",
            if (push) "会中断当前任务。" else "这条消息将从队列中移除。",
            { selected = null },
        ) {
            busy = true
            m.act {
                try {
                    val p =
                        m.client()
                            .rpc(
                                "agent.queue.$op.request",
                                json(
                                    "agentId" to id,
                                    "messageId" to message,
                                    "activeTurnBehavior" to if (push) "interrupt" else null,
                                ),
                            )
                    check(p.optBoolean(if (push) "promoted" else "withdrawn")) { "消息已不在队列中" }
                } finally {
                    busy = false
                    refresh++
                }
            }
        }
    }
}

@Composable
internal fun UploadedImage(m: PaseoModel, image: Json) {
    var expanded by remember(image) { mutableStateOf(false) }
    val path = image.str("path").replace('\\', '/')
    val name = image.str("fileName", "图片")
    if (m.daemon == null) {
        Hint("$name · 联网查看图片")
        return
    }
    Row(
        Modifier.clickable { expanded = !expanded }.padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(I.Image, null, Modifier.size(18.dp), tint = accent)
        Text(
            name,
            Modifier.padding(start = 6.dp),
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (expanded) {
        Request(
            m,
            path,
            load = { c ->
                c.rpc(
                        "file_explorer_request",
                        json(
                            "cwd" to path.substringBeforeLast('/') + "/",
                            "path" to path.substringAfterLast('/'),
                            "mode" to "file",
                            "acceptBinary" to false,
                            "maxBytes" to 6291456,
                        ),
                    )
                    .getJSONObject("file")
            },
        ) { data ->
            val img = remember(data) { decodePreview(data) }
            if (img == null) Hint("无法预览图片")
            else Image(img, name, Modifier.fillMaxWidth().heightIn(max = 320.dp))
        }
    }
}

@Composable
fun Markdown(text: String, size: Float) {
    val context = LocalContext.current
    val markdown =
        remember(context) {
            Markwon.builder(context)
                .usePlugin(
                    object : io.noties.markwon.AbstractMarkwonPlugin() {
                        override fun configureConfiguration(
                            builder: io.noties.markwon.MarkwonConfiguration.Builder
                        ) {
                            builder.linkResolver { view, link ->
                                val uri = android.net.Uri.parse(link)
                                if (
                                    uri.scheme in listOf("https", "http") &&
                                        !uri.host.isNullOrEmpty()
                                )
                                    runCatching {
                                        view.context.startActivity(
                                            android.content.Intent(
                                                android.content.Intent.ACTION_VIEW,
                                                uri,
                                            )
                                        )
                                    }
                            }
                        }
                    }
                )
                .usePlugin(TablePlugin.create(context))
                .usePlugin(StrikethroughPlugin.create())
                .build()
        }
    val color = ink.toArgb()
    val link = accent.toArgb()
    AndroidView(
        factory = { ctx ->
            android.widget.TextView(ctx).apply {
                setTextIsSelectable(true)
                setLineSpacing(0f, 1.24f)
                includeFontPadding = false
            }
        },
        modifier = Modifier.fillMaxWidth(),
        update = { view ->
            view.textSize = size
            view.setTextColor(color)
            view.setLinkTextColor(link)
            if (view.tag != text) {
                markdown.setMarkdown(view, text)
                view.tag = text
            }
        },
    )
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
                req.str("title", req.str("name", "需要确认")),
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
            Field(answers[key].orEmpty(), "输入回答") { answers[key] = it }
        }
        val actions =
            req.rows("actions").ifEmpty {
                listOf(
                    json(
                        "behavior" to "allow",
                        "label" to if (questions.isEmpty()) "允许一次" else "提交回答",
                    ),
                    json("behavior" to "deny", "label" to "拒绝"),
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
