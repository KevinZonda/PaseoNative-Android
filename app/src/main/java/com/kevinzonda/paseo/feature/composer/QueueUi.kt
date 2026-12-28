package com.kevinzonda.paseo.feature.composer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.backdrop.CouiBackdrop
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.QueueAction
import com.kevinzonda.paseo.core.protocol.changeQueue
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.displayCount
import com.kevinzonda.paseo.feature.tools.Diagnostics
import com.kevinzonda.paseo.feature.tools.LogStep
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.TaskDockButton
import com.kevinzonda.paseo.navigation.TaskDockSlot
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive

private data class QueueBadge(val count: Int, val paused: Boolean, val error: Boolean, val sending: Boolean)

@Composable
internal fun QueueDock(m: PaseoModel, queue: LiveQueue, backdrop: CouiBackdrop, open: () -> Unit) {
    val items = queue.items
    val badge = if (items.isEmpty() && queue.error.isBlank() && !queue.held) null
        else QueueBadge(items.size, queue.held, queue.error.isNotBlank(), items.all { it.str("state") == "dispatching" })
    LaunchedEffect(badge) {
        if (badge != null) Diagnostics.record(LogStep.QueueVisible, count = badge.count)
    }
    TaskDockSlot(badge) { state ->
        val count = displayCount(state.count)
        val label = when {
            state.error -> ui("队列异常")
            state.paused && state.count == 0 -> ui("队列暂停")
            state.paused -> ui("已暂停 {0}", count)
            state.sending -> ui("正在发送")
            else -> ui("排队 {0}", count)
        }
        TaskDockButton(
            backdrop, m.glass,
            onClick = { if (badge != null) open() },
            modifier = Modifier.padding(start = 16.dp).semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
                contentDescription = ui("消息队列")
            },
        ) {
            Icon(
                when {
                    state.error -> I.SyncProblem
                    state.paused -> I.Pause
                    else -> I.Schedule
                },
                null,
                Modifier.size(16.dp),
                tint = if (state.error) palette.error else accent,
            )
            Text(label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun QueueSheet(m: PaseoModel, id: String, queue: LiveQueue, close: () -> Unit) {
    val client = m.daemon
    val route = Conversation(m.active?.uid ?: return, m.workspaceId, id)
    val draft = remember(route) { m.queueDraft(route) }
    val sheet = rememberCoroutineScope()
    fun current() = m.daemon === client && m.agentId == id && m.workspaceId == route.workspace
    var busy by remember(client, route) { mutableStateOf(false) }
    var selected by remember(client, route) { mutableStateOf<Pair<String, String>?>(null) }
    var problem by remember(client, route) { mutableStateOf("") }
    Sheet(ui("消息队列"), close) {
        if (client != null && queue.client == null) {
            Hint(ui("当前主机不支持消息队列"), Modifier.padding(18.dp))
            return@Sheet
        }
        if (problem.isNotBlank()) Text(problem, Modifier.padding(18.dp), color = palette.error)
        if (queue.error.isNotBlank()) {
            Line(I.SyncProblem, ui("重试"), queue.error, color = palette.error) { queue.refresh() }
        } else if (queue.held) {
            Line(I.Pause, ui("队列暂停"), ui("发送新消息后继续"))
        }
        if (queue.items.isEmpty() && queue.error.isBlank() && !queue.held) {
            if (queue.loading) Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                Spinner(Modifier.size(24.dp), strokeWidth = 2.dp)
            } else Empty(I.DoneAll, ui("没有排队中的消息"))
        }
        queue.items.forEach { msg ->
            key(msg.id) {
                val available = client != null && !queue.loading && !busy && !draft.withdrawing && queue.error.isBlank() && msg.str("state") == "queued"
                SelectionContainer {
                    Text(
                        msg.str("text", ui("附件")),
                        Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
                val details = listOfNotNull(
                    msg.rows("attachments").size.takeIf { it > 0 }?.let { ui("{0} 个附件", displayCount(it)) },
                    msg.optJSONObject("providerSwitch")?.let { ui("切换至 ") + it.str("provider") },
                    if (msg.str("state") == "dispatching") ui("正在发送") else null,
                )
                if (details.isNotEmpty()) Hint(details.joinToString("  "), Modifier.padding(horizontal = 20.dp))
                FlowRow(Modifier.padding(horizontal = 12.dp)) {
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
        if (client != null && queue.error.isBlank()) Line(I.Refresh, ui("刷新队列")) { problem = ""; queue.refresh() }
    }
    selected?.let { (message, op) ->
        val push = op == "promote"
        val edit = op == "edit"
        Confirm(
            if (edit) ui("取回编辑？") else if (push) ui("立即发送？") else ui("撤回消息？"),
            if (edit) ui("撤回后可在输入框修改并重新发送。") else if (push) ui("会中断当前任务。") else ui("这条消息将从队列中移除。"),
            { selected = null },
        ) {
            if (client == null || queue.loading || busy || draft.withdrawing || !current()) return@Confirm
            if (queue.error.isNotBlank() || queue.items.none { it.id == message && it.str("state") == "queued" }) {
                problem = ui("消息已开始发送或已不在队列中，草稿未更改")
                return@Confirm
            }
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
                    val action = if (push) QueueAction.Promote else QueueAction.Withdraw
                    val p = client.changeQueue(id, message, action)
                    if (m.daemon !== client) return@act
                    if (edit) {
                        draft.receive(p, id, message)
                        // The withdrawal outlives this sheet. A new menu may already own the close callback.
                        if (sheet.isActive && current()) close()
                    } else check(action.confirmed(p)) { ui("消息已不在队列中") }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (current()) {
                        problem = e.message?.take(260) ?: ui("队列操作失败")
                        m.report(e)
                    }
                } finally {
                    if (edit) draft.withdrawing = false
                    busy = false
                    queue.refresh()
                }
            }
        }
    }
}
