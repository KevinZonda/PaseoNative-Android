package com.kevinzonda.paseo.feature.host

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.withHostChannel
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.Timeline
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal suspend fun RoutedHostClient.messages(agent: String): List<Entry> {
    val page = projectedTimeline(agent)
    val timeline = Timeline()
    check(timeline.replace(page))
    return timeline.snapshot().filter {
        it.text.isNotBlank() && (it.type == "user_message" || it.type == "assistant_message")
    }
}

/** A transient view. Never put a downstream host or its pages in local host storage. */
@Composable
internal fun RoutedHostSessions(client: Daemon, info: Json, host: Json?) {
    if (!info.canBrowseRoute(host)) return
    val server = (host ?: info).str("serverId")
    val name = host?.str("label", server) ?: client.host.name
    val title = if (host == null) ui("查看本机会话") else ui("查看远程会话")
    key(client, server, host?.str("registrationId")) {
        var show by remember { mutableStateOf(false) }
        Line(I.OpenInNew, title) { show = true }
        if (show) Sheet(name, { show = false }) {
            var selected by remember { mutableStateOf<Json?>(null) }
            var query by remember { mutableStateOf("") }
            var search by remember { mutableStateOf("") }
            var reload by remember { mutableIntStateOf(0) }
            val agent = selected
            var canReply by remember(agent?.id) { mutableStateOf(false) }
            if (agent != null) {
                Line(I.ArrowBack, ui("返回会话列表"), agent.title) { selected = null }
                Line(I.Refresh, ui("刷新会话"), ui("仅显示最近的文字消息")) { reload++ }
                if (canReply) key(agent.id) {
                    RoutedReply(client, info, host, name, agent) { reload++ }
                }
            } else {
                SearchField(query, ui("搜索主机会话")) { if (it.length <= 256) query = it }
                Line(if (query != search) I.Search else I.Refresh,
                    if (query != search) ui("搜索") else ui("刷新列表"), ui("最多显示 50 个会话")) {
                    search = query
                    reload++
                }
            }
            key(agent?.id, search, reload) {
                var loading by remember { mutableStateOf(true) }
                var failed by remember { mutableStateOf(false) }
                var agents by remember { mutableStateOf(emptyList<Json>()) }
                var entries by remember { mutableStateOf(emptyList<Entry>()) }
                LaunchedEffect(Unit) {
                    try {
                        if (agent == null)
                            agents = client.withHostChannel(info, host) { it.agents(search) }
                        else
                            client.withHostChannel(info, host) { it.messages(agent.id) to it.canQueue }
                                .let { (history, writable) ->
                                    entries = history
                                    canReply = writable && info.workspaceAllows("workspace.write", hub = true) &&
                                        (host == null || host.workspaceAllows("workspace.write", hub = true))
                                }
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        failed = true
                    } finally {
                        loading = false
                    }
                }
                when {
                    loading -> BusyLine(Modifier.fillMaxWidth())
                    failed -> Line(I.Refresh, ui("重试"), ui("无法读取主机会话，请检查连接和访问权限。")) { reload++ }
                    agent == null && agents.isEmpty() -> Hint(ui("没有找到会话"), Modifier.padding(16.dp))
                    agent == null -> agents.forEach { row ->
                        Line(I.ChevronRight, row.title, row.cwd) { selected = row }
                    }
                    entries.isEmpty() -> Hint(ui("暂无消息"), Modifier.padding(16.dp))
                    else -> entries.forEachIndexed { index, entry ->
                        val label = if (entry.type == "user_message") ui("用户消息 #{0}", index + 1)
                            else ui("助手消息 #{0}", index + 1)
                        PanelSection(label)
                        Text(entry.text, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun RoutedReply(
    client: Daemon, info: Json, host: Json?, name: String, agent: Json, refresh: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    // A retry after an uncertain response keeps the ID until the user edits the text.
    val id = remember(input) { "msg_" + uuid().replace("-", "") }
    Field(input, ui("发送文字到此会话"), Modifier.padding(horizontal = 16.dp), multi = true) {
        if (!sending) {
            input = it
            notice = ""
        }
    }
    if (sending) BusyLine(Modifier.fillMaxWidth())
    else if (input.isNotBlank()) Line(I.Send, ui("发送消息"), ui("目标主机 {0}", name)) { pending = true }
    if (notice.isNotBlank()) Hint(notice, Modifier.padding(16.dp))
    if (pending) Confirm(ui("发送到「{0}」？", agent.title),
        name + "  " + (host ?: info).str("serverId") + "\n" + ui("若有任务正在运行，消息将排队等待。"),
        { pending = false }, ui("发送")) {
        if (sending || client.closed.isCompleted) return@Confirm
        val text = input
        sending = true
        scope.launch {
            try {
                val queued = client.withHostChannel(info, host) { channel ->
                    channel.queueText(agent, text, id)
                }
                notice = if (queued) ui("消息已加入队列") else ui("消息已发送")
                input = ""
                refresh()
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                notice = ui("未确认送达，请刷新会话后再决定是否重试。")
            } finally {
                sending = false
            }
        }
    }
}
