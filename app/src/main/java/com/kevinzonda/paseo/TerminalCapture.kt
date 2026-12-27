package com.kevinzonda.paseo

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*

private const val CaptureRows = 500

// start/end are inclusive. Negative offsets are counted from the live tail.
internal fun terminalCaptureRequest(terminal: String, end: Int) = json(
    "terminalId" to terminal, "stripAnsi" to true,
    "start" to if (end < 0) -CaptureRows else maxOf(0, end - CaptureRows + 1),
    "end" to end,
)

internal data class TerminalCapturePage(val first: Int, val last: Int, val total: Int, val text: String)

internal fun Json.terminalCapturePage(terminal: String, end: Int): TerminalCapturePage {
    val total = optInt("totalLines", -1)
    val last = if (end < 0) total - 1 else minOf(end, total - 1)
    val lines = values("lines")
    check(str("terminalId") == terminal && total >= 0 && optJSONArray("lines") != null &&
        lines.size <= minOf(CaptureRows, last + 1)) { ui("无法读取终端输出") }
    return TerminalCapturePage(last + 1 - lines.size, last, total, lines.joinToString("\n"))
}

@Composable
internal fun TerminalCapture(m: PaseoModel, client: Daemon, terminal: String, close: () -> Unit) {
    var end by remember { mutableIntStateOf(-1) }
    var refresh by remember { mutableIntStateOf(0) }
    val positions = key(client, terminal, refresh) { rememberSaveableStateHolder() }
    Sheet(ui("查看终端输出"), close) {
        Line(I.Refresh, ui("刷新并查看最新输出")) {
            end = -1
            refresh++
        }
        val requestedEnd = end
        Request(m, client, terminal, requestedEnd, refresh, load = { c ->
            check(c === client && m.info.workspaceAllows("workspace.read")) { ui("连接已更改") }
            c.rpc("capture_terminal_request", terminalCaptureRequest(terminal, requestedEnd))
        }) { data ->
            val page = remember(data) {
                runCatching { data.terminalCapturePage(terminal, requestedEnd) }.getOrNull()
            }
            if (page == null) {
                Hint(ui("无法读取终端输出"))
                return@Request
            }
            if (page.first > page.last) {
                Hint(ui("没有可读取的终端输出"))
                return@Request
            }
            val copy = rememberBlockCopy(page.text)
            Line(I.ContentCopy, ui("复制当前页"), ui("第 {0}–{1} 行，共 {2} 行", page.first + 1, page.last + 1, page.total)) {
                copy(BlockCopyFormat.Markdown)
            }
            if (page.first > 0) Line(I.History, ui("查看更早的输出")) { end = page.first - 1 }
            if (page.last < page.total - 1) Line(I.Refresh, ui("查看更新的输出")) {
                end = minOf(page.last + CaptureRows, page.total - 1)
            }
            TerminalCaptureText(page, positions)
        }
    }
}

@Composable
internal fun TerminalCaptureText(page: TerminalCapturePage, positions: SaveableStateHolder) {
    // Revisit a page where it was left. Explicit refresh creates a fresh set of positions.
    positions.SaveableStateProvider(page.last) {
        val vertical = rememberScrollState(if (page.last == page.total - 1) Int.MAX_VALUE else 0)
        SelectionContainer(
            Modifier.fillMaxWidth().heightIn(max = 385.dp).padding(12.dp)
                .verticalScroll(vertical).horizontalScroll(rememberScrollState())
        ) {
            Text(page.text, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
    }
}
