package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Match the bundled screen.js theme for applications that query the PTY palette.
internal fun terminalDefaultColors() =
    json("background" to "#101216", "foreground" to "#e7e9f2", "cursor" to "#9cbcff")

internal fun terminalRestoreOptions(cols: Int, rows: Int, writable: Boolean) =
    json("mode" to "visible-snapshot", "scrollbackLines" to 500).apply {
        if (writable) put("size", json("cols" to cols, "rows" to rows))
    }

internal suspend fun Daemon.listTerminals(workspaceId: String, cwd: String? = null): Json =
    rpc("list_terminals_request", json("workspaceId" to workspaceId, "cwd" to cwd))

internal fun terminalCreationFields(workspace: Json, info: Json, profile: Json?): Json {
    val features = info.obj("features")
    return json(
        "workspaceId" to workspace.id,
        "cwd" to workspace.cwd,
        "terminalId" to if (features.optBoolean("terminalCreateWithId")) uuid() else null,
        "defaultColors" to terminalDefaultColors().takeIf { features.optBoolean("terminal-palette-ownership") },
        "name" to profile?.getString("name"),
        "command" to profile?.getString("command"),
        "args" to profile?.getJSONArray("args"),
    )
}

internal suspend fun Daemon.createTerminal(workspace: Json, info: Json, profile: Json?): Json =
    rpc("create_terminal_request", terminalCreationFields(workspace, info, profile)).getJSONObject("terminal")

internal suspend fun Daemon.killTerminal(id: String) {
    val reply = rpc("kill_terminal_request", json("terminalId" to id))
    check(reply.optBoolean("success")) { ui("终端未结束") }
}

internal suspend fun Daemon.renameTerminal(id: String, title: String) {
    val reply = rpc("terminal.rename.request", json("terminalId" to id, "title" to title))
    check(reply.optBoolean("success")) { ui("重命名失败") }
}

internal fun Daemon.terminalInput(id: String, message: Json) =
    send("terminal_input", json("terminalId" to id, "message" to message))

internal fun terminalKeys(data: String) = json("type" to "input", "data" to data)

internal fun terminalResize(cols: Int, rows: Int, claim: Boolean) = json(
    "type" to "resize", "cols" to cols, "rows" to rows, "intent" to if (claim) "claim" else "update",
)

internal fun Json.terminalPaletteClaim(): Json? =
    if (obj("features").optBoolean("terminal-palette-ownership"))
        json("type" to "palette", "intent" to "claim", "defaultColors" to terminalDefaultColors())
    else null

// Keep the subscription on its original socket even if the view is disposed during the handshake.
internal suspend fun Daemon.withTerminalOutput(
    id: String, cols: Int, rows: Int, writable: Boolean,
    attached: suspend (slot: Int, subscription: String) -> Unit,
) {
    var subscription: String? = null
    try {
        val response = withContext(NonCancellable) {
            rpc("subscribe_terminal_request", json(
                "terminalId" to id, "restore" to terminalRestoreOptions(cols, rows, writable),
            )).also { subscription = it.str("subscriptionId") }
        }
        currentCoroutineContext().ensureActive()
        attached(response.getInt("slot"), subscription.orEmpty())
    } finally {
        if (subscription == "") runCatching {
            send("unsubscribe_terminal_request", json("terminalId" to id))
        } else release(subscription)
    }
}

internal const val TerminalCaptureRows = 500

// start/end are inclusive. Negative offsets are counted from the live tail.
internal fun terminalCaptureRequest(terminal: String, end: Int) = json(
    "terminalId" to terminal, "stripAnsi" to true,
    "start" to if (end < 0) -TerminalCaptureRows else maxOf(0, end - TerminalCaptureRows + 1),
    "end" to end,
)

internal data class TerminalCapturePage(val first: Int, val last: Int, val total: Int, val text: String)

internal fun Json.terminalCapturePage(terminal: String, end: Int): TerminalCapturePage {
    val total = optInt("totalLines", -1)
    val last = if (end < 0) total - 1 else minOf(end, total - 1)
    val lines = values("lines")
    check(str("terminalId") == terminal && total >= 0 && optJSONArray("lines") != null &&
        lines.size <= minOf(TerminalCaptureRows, last + 1)) { ui("无法读取终端输出") }
    return TerminalCapturePage(last + 1 - lines.size, last, total, lines.joinToString("\n"))
}

internal suspend fun Daemon.captureTerminal(id: String, end: Int): Result<TerminalCapturePage> {
    val data = rpc("capture_terminal_request", terminalCaptureRequest(id, end))
    return runCatching { data.terminalCapturePage(id, end) }
}
