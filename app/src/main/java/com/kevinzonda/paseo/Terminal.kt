package com.kevinzonda.paseo

import android.annotation.SuppressLint
import android.webkit.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

private const val ORIGIN = "https://appassets.androidplatform.net/"

private class TerminalBridge(
    val sendData: (String, String) -> Unit,
    val onSize: (Int, Int) -> Unit,
    val onReplay: (String, Boolean) -> Unit,
) {
    @JavascriptInterface fun send(epoch: String, data: String) = sendData(epoch, data)

    @JavascriptInterface fun resize(cols: Int, rows: Int) = onSize(cols, rows)

    @JavascriptInterface fun replayed(token: String, success: Boolean) = onReplay(token, success)
}

@Composable
fun TerminalScreen(m: PaseoModel) {
    val workspace = m.space ?: return
    val tabs = m.tabs
    val current = tabs.terminalId
    val host = m.active?.uid ?: return
    val c = m.daemon
    if (c != null && !m.info.workspaceAllows("workspace.read")) {
        Screen(m, ui("终端")) { Empty(I.Terminal, ui("当前账号没有读取终端的权限")) }
        return
    }
    val writable = m.info.canWriteTerminal()
    var refresh by remember { mutableIntStateOf(0) }
    var kill by remember(c, workspace.id, current) { mutableStateOf(false) }
    var rename by remember(c, workspace.id, current) { mutableStateOf(false) }
    var chooser by remember(c, workspace.id, current) { mutableStateOf(false) }
    var profiles by remember(c, workspace.id, current) { mutableStateOf(false) }
    var capture by remember(c, workspace.id, current) { mutableStateOf(false) }
    var terminals by
        remember(c, workspace.id, current, refresh) { mutableStateOf<List<Json>?>(null) }
    var problem by remember(c, workspace.id, current, refresh) { mutableStateOf("") }
    LaunchedEffect(refresh, c, workspace.id, current) {
        if (c == null) return@LaunchedEffect
        try {
            c.observeWorkspaceTerminals(workspace) { list ->
                if (c === m.daemon && m.workspaceId == workspace.id && tabs.terminalId == current) {
                    terminals = list
                    tabs.snapshot(workspace.id, list)
                }
            }
        } catch (e: Exception) {
            ensureActive()
            problem = e.message.orEmpty().ifBlank { ui("无法获取终端列表") }
        }
    }
    val selected = terminals?.find { it.id == current }
    val ended = tabs.ended(current)
    val caption =
        tabs.group.current
            ?.takeIf { it.kind == TabKind.Terminal && it.id == current }
            ?.let { tabs.group.terminalTitle(it) }
    Screen(
        m,
        caption ?: ui("终端"),
        buttons = {
            NavigationTabs(m)
            if (c != null) {
                Action(I.List, ui("终端列表")) { chooser = true }
                if (!writable && selected != null && !ended)
                    Action(I.ContentCopy, ui("查看终端输出")) { capture = true }
                else if (writable && selected != null && !ended) {
                    Action(I.Edit, ui("重命名")) { rename = true }
                    Action(I.DeleteOutline, ui("结束终端")) { kill = true }
                } else if (writable && !tabs.creatingTerminal) Action(I.Add, ui("新建终端")) { tabs.createTerminal() }
            }
        },
    ) {
        if (LocalWorkspaceLayout.current.split && tabs.group.tabs.size > 1)
            WorkspaceTabStrip(m, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
        when {
            // The renderer belongs to a terminal, not to its current socket. Keep its output
            // through reconnect and list validation, but only subscribe after checking membership.
            current.isNotEmpty() && !ended && (terminals == null || selected != null) ->
                key(host, workspace.id, current, writable) {
                    TerminalView(m, c.takeIf { selected != null }, host, workspace.id, current, problem) {
                        refresh++
                    }
                }
            c == null -> Empty(I.CloudOff, ui("终端已断开"), ui("恢复连接后将重新连接原来的终端。"))
            problem.isNotBlank() -> Line(I.Refresh, ui("重新加载"), problem) { refresh++ }
            terminals == null -> BusyLine(Modifier.fillMaxWidth())
            current.isEmpty() -> {
                if (terminals.isNullOrEmpty()) Empty(I.Terminal, ui("暂无终端"),
                    if (writable) ui("点右上角加号，在当前工作区启动 Shell。") else "")
                LazyColumn {
                    items(terminals.orEmpty(), key = { it.id }) { t ->
                        Line(I.Terminal, t.title, t.str("cwd")) { tabs.terminal(t) }
                    }
                }
            }
            else -> {
                Empty(I.Terminal, ui("终端已结束或不可用"))
                Line(I.Refresh, ui("重新检查")) { refresh++ }
                Line(I.Close, ui("关闭标签")) {
                    tabs.close(setOf(WorkspaceTab(TabKind.Terminal, current).key))
                }
            }
        }
    }
    if (capture && c != null && selected != null && !ended)
        TerminalCapture(m, c, current) { capture = false }
    if (profiles && c != null && writable)
        TerminalProfileLauncher(m, c, workspace.id) { profiles = false }
    if (chooser)
        Sheet(ui("工作区终端"), { chooser = false }) {
            if (c != null && selected != null && !ended)
                Line(I.ContentCopy, ui("查看终端输出"), selected.title) {
                    chooser = false
                    capture = true
                }
            TerminalChoices(terminals.orEmpty(), current) { t ->
                chooser = false
                if (t.id != current) tabs.terminal(t)
            }
            Line(I.Refresh, ui("刷新列表")) { refresh++ }
            if (c == null || !writable) return@Sheet
            Line(I.Tune, ui("用配置新建终端")) {
                chooser = false
                profiles = true
            }
            Line(I.Add, ui("新建终端")) {
                chooser = false
                tabs.createTerminal()
            }
        }
    if (kill && selected != null && c != null && writable)
        Confirm(
            ui("结束终端？"),
            ui("将中止 ") + selected.title + ui(" 中正在运行的进程。仅关闭标签可保留进程。"),
            { kill = false },
            ui("结束进程"),
            dangerous = true,
        ) {
            m.act {
                val reply = c.rpc("kill_terminal_request", json("terminalId" to current))
                check(reply.optBoolean("success")) { ui("终端未结束") }
                if (m.daemon === c) {
                    tabs.exited(current)
                    if (tabs.terminalId == current)
                        tabs.close(setOf(WorkspaceTab(TabKind.Terminal, current).key))
                }
            }
        }
    if (rename && selected != null && c != null && writable)
        Prompt(ui("重命名终端"), selected.title, close = { rename = false }) { name ->
            m.act {
                val reply =
                    c.rpc("terminal.rename.request", json("terminalId" to current, "title" to name))
                check(reply.optBoolean("success")) { ui("重命名失败") }
                refresh++
            }
        }
}

@Composable
internal fun TerminalChoices(terminals: List<Json>, current: String, select: (Json) -> Unit) {
    ChoiceGroup {
        terminals.forEach { t ->
            ChoiceRow(t.title, t.id == current, t.str("cwd"), icon = I.Terminal) { select(t) }
        }
    }
}

// A null draft is direct mode. An empty command draft must never submit the remote line.
internal fun sendTerminalKey(
    key: String,
    draft: String?,
    currentDraft: String,
    send: (String) -> Boolean,
    clearDraft: () -> Unit,
) {
    // Never edit a remote input line behind the local editor (history, completion, etc.).
    if (draft == null || key == "\u0003") {
        send(key)
    } else if (key == "\r" && draft.isNotEmpty() && draft == currentDraft && send(draft + "\r")) {
        clearDraft()
    }
}

/** The renderer can only read the five bundled assets and talk to its own terminal. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ColumnScope.TerminalView(
    m: PaseoModel,
    c: Daemon?,
    host: String,
    workspace: String,
    id: String,
    problem: String,
    retry: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val writable = m.info.canWriteTerminal()
    var web by remember { mutableStateOf<WebView?>(null) }
    var size by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val epoch = remember(c) { uuid() }
    var attached by remember(c) { mutableStateOf(false) }
    var pendingReplay by remember(c) { mutableStateOf(epoch) }
    val streamFailure = remember(c) { CompletableDeferred<String>() }
    val command = m.tabs.command(id)
    val commandMode = m.tabs.commandMode(id)
    var control by remember(c) { mutableStateOf(TerminalControl.Off) }
    var failure by remember(c, problem) { mutableStateOf(problem) }
    fun current() =
        m.page == Page.Terminal && m.active?.uid == host && m.workspaceId == workspace &&
            id == m.tabs.terminalId && !m.tabs.ended(id)
    fun input(message: Json): Boolean {
        if (c == null || c !== m.daemon || !current() || !m.info.canWriteTerminal()) return false
        return try {
            c.send("terminal_input", json("terminalId" to id, "message" to message))
            true
        } catch (e: Exception) {
            m.report(e)
            false
        }
    }
    fun send(s: String): Boolean {
        if (!attached || pendingReplay.isNotEmpty() || s.isEmpty()) return false
        val sent = input(json("type" to "input", "data" to control.encode(s)))
        if (sent) control = control.afterKey()
        return sent
    }
    // WebView.factory runs only once. Resolve the current sender on the main thread and
    // reject callbacks already posted by a previous socket, even for the same terminal.
    val receiveKey by rememberUpdatedState<(String, String) -> Unit> { source, text ->
        if (source == epoch && !m.tabs.commandMode(id)) send(text)
    }
    val receiveReplay by rememberUpdatedState<(String, Boolean) -> Unit> { token, success ->
        if (token == pendingReplay && !streamFailure.isCompleted) {
            if (success) {
                pendingReplay = ""
                attached = true
            } else streamFailure.complete("")
        }
    }
    LaunchedEffect(web, size != null, epoch, attached, commandMode) {
        if (size != null) web?.evaluateJavascript(
            "window.setInputEpoch('${if (attached && writable) epoch else ""}', ${!commandMode})", null,
        )
    }
    fun resize(cols: Int, rows: Int, intent: String) {
        input(
            json(
                "type" to "resize",
                "cols" to cols,
                "rows" to rows,
                "intent" to intent,
            )
        )
    }
    LaunchedEffect(c, size, attached, pendingReplay) {
        val (cols, rows) = size ?: return@LaunchedEffect
        if (attached && pendingReplay.isEmpty()) resize(cols, rows, "update")
    }
    LaunchedEffect(c, web, size != null) {
        val view = web ?: return@LaunchedEffect
        val (cols, rows) = size ?: return@LaunchedEffect
        if (c == null || m.daemon !== c || !current()) return@LaunchedEffect
        if (writable) {
            resize(cols, rows, "claim")
            if (m.info.obj("features").optBoolean("terminal-palette-ownership"))
                input(json("type" to "palette", "intent" to "claim", "defaultColors" to terminalDefaultColors()))
        }
        val sink = TerminalSlot(
            terminalId = id,
            current = { isActive && m.daemon === c && current() && !streamFailure.isCompleted },
            fail = { streamFailure.complete(it) },
        ) { bytes, opcode ->
            val token = if (opcode in 4..6) uuid().also { pendingReplay = it } else ""
            view.evaluateJavascript("window.frame('${bytes.b64()}',$opcode,'$token')", null)
        }
        m.terminalSink = sink
        var subscription: String? = null
        try {
            val result =
                withContext(NonCancellable) {
                    c.rpc(
                            "subscribe_terminal_request",
                            json(
                                "terminalId" to id,
                                "restore" to terminalRestoreOptions(cols, rows, writable),
                            ),
                        )
                        .also { subscription = it.str("subscriptionId") }
                }
            ensureActive()
            if (m.terminalSink !== sink || m.daemon !== c || !current()) return@LaunchedEffect
            if (!streamFailure.isCompleted) sink.bind(result.getInt("slot"), subscription.orEmpty())
            val watchdog = launch {
                snapshotFlow { pendingReplay }.collectLatest { token ->
                    if (token.isNotEmpty()) {
                        delay(30_000)
                        streamFailure.complete("")
                    }
                }
            }
            val message = streamFailure.await()
            watchdog.cancel()
            error(message.ifBlank { ui("终端画面恢复失败，请重试") })
        } catch (e: Exception) {
            ensureActive()
            attached = false
            failure = e.message.orEmpty().ifBlank { ui("无法连接终端") }
        } finally {
            if (m.terminalSink === sink) m.terminalSink = null
            if (subscription == "") runCatching {
                c.send("unsubscribe_terminal_request", json("terminalId" to id))
            } else c.release(subscription)
        }
    }
    AndroidView(
        modifier = Modifier.fillMaxWidth().weight(1f).background(Color(0xff101216)).padding(7.dp),
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(0xff101216.toInt())
                layoutParams = android.view.ViewGroup.LayoutParams(-1, -1)
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkLoads = true
                webChromeClient =
                    object : WebChromeClient() {
                        override fun onConsoleMessage(msg: ConsoleMessage) = true
                    }
                webViewClient =
                    object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            val height =
                                (view.height / view.resources.displayMetrics.density).toInt()
                            view.evaluateJavascript(
                                "window.setHeight && window.setHeight($height)",
                                null,
                            )
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest,
                        ) = true

                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse {
                            return WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                ByteArrayInputStream(byteArrayOf()),
                            )
                        }
                    }
                addJavascriptInterface(
                    TerminalBridge(
                        { source, text -> scope.launch { receiveKey(source, text) } },
                        { x, y ->
                            scope.launch { size = x.coerceIn(2, 600) to y.coerceIn(1, 500) }
                        },
                        { token, success -> scope.launch { receiveReplay(token, success) } },
                    ),
                    "Session",
                )
                addOnLayoutChangeListener { view, l, t, r, b, _, _, _, _ ->
                    val height = ((b - t) / view.resources.displayMetrics.density).toInt()
                    evaluateJavascript("window.setHeight && window.setHeight($height)", null)
                }
                web = this
                fun asset(name: String) =
                    ctx.assets.open(name).bufferedReader().use { it.readText() }
                val html =
                    asset("terminal.html")
                        .replace(
                            "<link rel=\"stylesheet\" href=\"xterm.css\">",
                            "<style>" + asset("xterm.css") + "</style>",
                        )
                        .replace("script-src 'self'", "script-src 'unsafe-inline'")
                        .let { doc ->
                            listOf("xterm.js", "addon-fit.js", "screen.js").fold(doc) { result, file
                                ->
                                result.replace(
                                    "<script src=\"$file\"></script>",
                                    "<script>\n" + asset(file) + "\n</script>",
                                )
                            }
                        }
                loadDataWithBaseURL(ORIGIN, html, "text/html", "UTF-8", null)
            }
        },
        onRelease = {
            it.removeJavascriptInterface("Session")
            it.destroy()
        },
    )
    val canSubmit = attached && pendingReplay.isEmpty() && command.isNotEmpty()
    val draft = command.takeIf { commandMode }
    fun handleKey(key: String) {
        if (!current() || m.tabs.commandMode(id) != commandMode) return
        sendTerminalKey(key, draft, m.tabs.command(id), ::send) { m.tabs.command(id, "") }
    }
    if (writable && commandMode)
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Field(command, ui("命令"), Modifier.weight(1f)) {
                if (current()) m.tabs.command(id, it)
            }
            Box(
                Modifier.size(44.dp).semantics {
                    role = Role.Button
                    if (!canSubmit) disabled()
                }.then(if (canSubmit) Modifier.tactile { handleKey("\r") } else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    I.Send, ui("发送命令"), Modifier.size(21.dp),
                    tint = if (canSubmit) accent else muted.copy(alpha = .45f),
                )
            }
        }
    if (!attached) {
        when {
            m.daemon == null ->
                Line(
                    I.CloudOff, ui("终端已断开"), ui("恢复连接后将重新连接原来的终端。"),
                    end = { Action(I.Refresh, ui("重新连接终端")) { if (current()) m.retry() } },
                )
            failure.isNotEmpty() ->
                Line(
                    I.CloudOff, ui("终端已断开"), failure, color = palette.error,
                    end = { Action(I.Refresh, ui("重新连接终端"), click = retry) },
                    click = retry,
                )
            else -> Row(
                Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Spinner(Modifier.size(18.dp), strokeWidth = 2.dp)
                Hint(ui("正在连接"))
            }
        }
        return
    }
    if (!writable) {
        Hint(ui("只读终端"), Modifier.padding(14.dp))
        return
    }
    TerminalToolbar(
        commandMode = commandMode,
        toggleCommand = {
            if (current()) {
                control = TerminalControl.Off
                m.tabs.commandMode(id, !commandMode)
            }
        },
        hasDraft = command.isNotEmpty(),
        control = control,
        setControl = {
            control = it
            if (it != TerminalControl.Off) {
                // Send the next keystroke to xterm even when the command draft had focus.
                web?.apply {
                    requestFocus()
                    evaluateJavascript("term.focus()", null)
                }
            }
        },
        canSubmit = canSubmit,
        send = ::handleKey,
    )
}
