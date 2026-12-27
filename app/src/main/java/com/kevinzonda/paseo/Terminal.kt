package com.kevinzonda.paseo

import android.annotation.SuppressLint
import android.webkit.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import kotlinx.coroutines.*

private const val ORIGIN = "https://appassets.androidplatform.net/"

private class TerminalBridge(val sendData: (String) -> Unit, val onSize: (Int, Int) -> Unit) {
    @JavascriptInterface fun send(data: String) = sendData(data)

    @JavascriptInterface fun resize(cols: Int, rows: Int) = onSize(cols, rows)
}

@Composable
fun TerminalScreen(m: PaseoModel) {
    val workspace = m.space ?: return
    var current by rememberSaveable(workspace.id) { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var create by remember { mutableStateOf(false) }
    var kill by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var chooser by remember { mutableStateOf(false) }
    var terminals by remember { mutableStateOf(listOf<Json>()) }
    fun fields() = json("workspaceId" to workspace.id, "cwd" to workspace.cwd)
    LaunchedEffect(refresh, m.daemon) {
        val c = m.daemon ?: return@LaunchedEffect
        try {
            terminals = c.rpc("list_terminals_request", fields()).rows("terminals")
        } catch (e: Exception) {
            m.report(e)
        }
    }
    Screen(
        m,
        "终端",
        buttons = {
            if (current.isNotEmpty()) {
                Action(I.Edit, "重命名") { rename = true }
                Action(I.DeleteOutline, "结束终端") { kill = true }
            }
            Action(I.List, "切换终端") {
                refresh++
                chooser = true
            }
            Action(I.Add, "新建终端") { create = true }
        },
    ) {
        if (current.isEmpty()) {
            if (terminals.isEmpty()) Empty(I.Terminal, "暂无终端", "点右上角加号，在当前工作区启动 Shell。")
            LazyColumn {
                items(terminals) { t -> Line(I.Terminal, t.title, t.str("cwd")) { current = t.id } }
            }
        } else
            m.daemon?.let { c ->
                key(c, current) {
                    TerminalView(m, c, current) {
                        current = ""
                        refresh++
                    }
                }
            }
    }
    if (chooser)
        Sheet("终端", { chooser = false }) {
            terminals.forEach { t ->
                Line(I.Terminal, t.title, t.str("cwd")) {
                    current = t.id
                    chooser = false
                }
            }
            Line(I.Add, "新建终端") {
                chooser = false
                create = true
            }
        }
    if (create)
        Confirm("新建终端？", workspace.cwd, { create = false }, "启动") {
            m.act {
                val term =
                    m.client().rpc("create_terminal_request", fields()).getJSONObject("terminal")
                current = term.id
                refresh++
            }
        }
    if (kill)
        Confirm("结束终端？", "正在运行的终端进程会被中止。", { kill = false }, "结束") {
            val id = current
            m.act {
                m.client().rpc("kill_terminal_request", json("terminalId" to id))
                current = ""
                refresh++
            }
        }
    if (rename)
        Prompt("重命名终端", close = { rename = false }) { name ->
            m.act {
                m.client()
                    .rpc("terminal.rename.request", json("terminalId" to current, "title" to name))
                refresh++
            }
        }
}

/** The renderer can only read the five bundled assets and talk to its own terminal. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ColumnScope.TerminalView(m: PaseoModel, c: Daemon, id: String, exit: () -> Unit) {
    val scope = rememberCoroutineScope()
    var web by remember { mutableStateOf<WebView?>(null) }
    var size by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var attached by remember { mutableStateOf(false) }
    var command by remember { mutableStateOf("") }
    var commandMode by remember { mutableStateOf(true) }
    var control by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
    fun input(message: Json) {
        try {
            c.send("terminal_input", json("terminalId" to id, "message" to message))
        } catch (e: Exception) {
            m.report(e)
        }
    }
    fun send(s: String) {
        if (!attached || s.isEmpty()) return
        val data =
            if (control && s.length == 1) (s[0].uppercaseChar().code and 31).toChar().toString()
            else s
        control = false
        input(json("type" to "input", "data" to data))
    }
    LaunchedEffect(size, attached) {
        val (cols, rows) = size ?: return@LaunchedEffect

        input(
            json(
                "type" to "resize",
                "cols" to cols,
                "rows" to rows,
                "intent" to if (attached) "update" else "claim",
            )
        )
    }
    LaunchedEffect(web, size != null) {
        val view = web ?: return@LaunchedEffect
        if (size == null) return@LaunchedEffect
        var slot = -1
        val early = mutableListOf<Triple<Int, ByteArray, Boolean>>()
        fun display(bytes: ByteArray, restore: Boolean) {

            view.evaluateJavascript("window.frame('${bytes.b64()}',$restore)", null)
        }
        val sink: (Int, ByteArray, Boolean) -> Unit = { index, bytes, restore ->
            if (index == slot) display(bytes, restore)
            else if (slot < 0 && early.size < 64) early.add(Triple(index, bytes, restore))
        }
        m.terminalSink = sink
        var subscription = ""
        try {
            val result =
                c.rpc(
                    "subscribe_terminal_request",
                    json(
                        "terminalId" to id,
                        "restore" to json("mode" to "visible-snapshot", "scrollbackLines" to 500),
                    ),
                )
            subscription = result.str("subscriptionId")
            slot = result.getInt("slot")
            early.filter { it.first == slot }.forEach { display(it.second, it.third) }
            early.clear()
            attached = true
            awaitCancellation()
        } catch (e: Exception) {
            if (e !is CancellationException) failure = e.message ?: "无法连接终端"
        } finally {
            if (m.terminalSink === sink) m.terminalSink = null
            if (subscription.isNotBlank() && c === m.daemon)
                m.act {
                    c.rpc("subscription.release.request", json("subscriptionId" to subscription))
                }
        }
    }
    if (failure.isNotEmpty()) Line(I.ErrorOutline, "返回终端列表", failure) { exit() }
    if (!attached && failure.isEmpty()) BusyLine(Modifier.fillMaxWidth())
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
                        { s -> scope.launch { send(s) } },
                        { x, y ->
                            scope.launch { size = x.coerceIn(2, 600) to y.coerceIn(1, 500) }
                        },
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
    if (commandMode)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Field(command, "命令", Modifier.weight(1f)) { command = it }
            Action(I.Send, "发送命令") {
                if (attached && command.isNotEmpty()) {
                    send(command + "\r")
                    command = ""
                }
            }
        }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(7.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        listOf(
                "命令" to "",
                "Ctrl" to "",
                "Esc" to "\u001b",
                "Tab" to "\t",
                "↑" to "\u001b[A",
                "↓" to "\u001b[B",
                "←" to "\u001b[D",
                "→" to "\u001b[C",
                "^C" to "\u0003",
                "↵" to "\r",
            )
            .forEach { (label, value) ->
                Text(
                    label,
                    Modifier.background(
                            if ((label == "Ctrl" && control) || (label == "命令" && commandMode))
                                palette.primaryContainer
                            else palette.surface,
                            RoundedCornerShape(11.dp),
                        )
                        .clickable {
                            when (label) {
                                "命令" -> commandMode = !commandMode
                                "Ctrl" -> control = !control
                                else -> send(value)
                            }
                        }
                        .padding(14.dp, 11.dp),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 15.sp,
                )
            }
    }
}
