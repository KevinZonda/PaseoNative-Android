package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@Composable
internal fun ChildDirectory(
    m: PaseoModel, parent: Json, children: List<Json>, managed: List<Json>, pane: Boolean = false,
) {
    val state = m.subagents
    val client = m.daemon
    val access = TrackAccess(m.info)
    val server = m.info.str("serverId")
    val id = parent.id
    val guard = navigationGuard(m)
    val operation = state.operation
    val done = finishedChildren(managed, children, access)
    var archive by remember(client) { mutableStateOf<ChildSelection?>(null) }
    var detach by remember(client) { mutableStateOf<Json?>(null) }
    val busy = operation.busy
    fun valid() = client != null && client === m.daemon && m.agentId == id &&
        state.operation === operation && m.page == Page.Chat && m.workspaceId == parent.str("workspaceId")
    fun current() = finishedChildren(
        m.foregroundAgents.filter { it.managedChild(server, id) }, state.all, TrackAccess(m.info)
    )
    fun execute(block: suspend (Daemon) -> String) {
        if (client == null || !valid() || operation.busy) return
        m.act {
            operation.execute { block(client) }
            if (valid()) {
                state.refresh()
                if (!state.visible || state.selected.isNotBlank()) m.error = operation.message
            }
        }
    }
    if (busy) Spinner(Modifier.padding(18.dp).size(20.dp), strokeWidth = 2.dp)
    else if (client != null && done.size > 0)
        LinkButton({ archive = done }, Modifier.padding(horizontal = 10.dp)) {
            Text(ui("归档已结束的子代理（{0}）", done.size))
        }
    if (operation.message.isNotBlank()) Hint(operation.message, Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
    if (children.isEmpty() && managed.isEmpty() && !state.loading) Empty(I.AccountTree, ui("暂无子代理"))
    LazyColumn(
        if (pane) Modifier.fillMaxSize()
        else Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * .62f).dp),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        items(managed, key = { "managed/${it.id}" }) { child ->
            val status = navigationStatusLabel(navigationStatus(child), child)
            Line(I.AccountTree, child.title, "$status  ${child.cwd}", end = {
                if (client != null && !busy) Row {
                    if (access.detach) Action(I.CallSplit, ui("分离 {0}", child.title)) { detach = child }
                    if (child.id in done.managed)
                        Action(I.Archive, ui("归档 {0}", child.title)) {
                            archive = ChildSelection(listOf(child.id), emptyList())
                        }
                }
            }) { if (!operation.busy) guard { m.open(child) } }
        }
        items(children, key = { "provider/${it.id}" }) { child ->
            ChildLine(state, child, client != null) {
                if (client != null && !busy && child.id in done.provider)
                    Action(I.Archive, ui("归档 {0}", child.childTitle)) {
                        archive = ChildSelection(emptyList(), listOf(child.id))
                    }
                else Icon(I.ChevronRight, null, Modifier.size(18.dp), tint = muted)
            }
        }
    }

    archive?.let { selection ->
        ArchiveConfirmation(m, selection.managed.toSet(), ui("归档 {0} 个子代理？", selection.size),
            ui("仅归档已结束的子代理，仍在运行或等待任务的会跳过。"), { archive = null }) {
            execute { c ->
                var archived = 0
                operation.progress(archived, selection.size)
                archiveChildren(id, server, selection, ::current, { type, args ->
                    if (!valid()) throw CancellationException()
                    c.rpc(type, args).also { if (!valid()) throw CancellationException() }
                }) { child, isManaged ->
                    operation.progress(++archived, selection.size)
                    if (isManaged) m.removeAgent(child)
                    else state.accept(json("kind" to "remove", "parentAgentId" to id, "subagentId" to child))
                }
            }
        }
    }
    detach?.let { child ->
        Confirm(ui("分离子代理？"), ui("“{0}”将脱离父会话，作为独立会话打开。", child.title),
            { detach = null }, ui("分离并打开")) {
            guard {
                execute { c ->
                    val args = json("agentId" to child.id)
                    val fresh = c.rpc("fetch_agent_request", args).obj("agent")
                    check(valid() && TrackAccess(m.info).detach && fresh.id == child.id &&
                        fresh.managedChild(server, id)) { ui("父会话已更改，请刷新重试") }
                    val reply = c.rpc("agent.detach.request", json("agentId" to child.id))
                    check(reply.str("agentId") == child.id && reply.optBoolean("accepted")) { ui("主机未确认分离") }
                    if (valid()) {
                        if (state.visible && state.selected.isBlank()) guard { m.open(fresh) }
                        m.reloadAgent(child.id)
                    }
                    ui("已分离")
                }
            }
        }
    }
}
