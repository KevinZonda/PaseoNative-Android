package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

internal suspend fun Daemon.forkAttachment(id: String, context: Json): Json? =
    rpc("agent.fork_context.request", Json(context.toString()).put("agentId", id))
        .optJSONObject("attachment")

internal suspend fun Daemon.syncQueue(id: String, subscribe: Boolean) =
    rpc("agent.queue.sync.request", json(
        "args" to json("agentId" to id),
        "subscribe" to if (subscribe) Json() else null,
    ))

internal enum class QueueAction(val request: String, private val confirmation: String) {
    Promote("agent.queue.promote.request", "promoted"),
    Withdraw("agent.queue.withdraw.request", "withdrawn");

    fun fields(agent: String, message: String) = json(
        "agentId" to agent,
        "messageId" to message,
        "activeTurnBehavior" to if (this == Promote) "interrupt" else null,
    )

    fun confirmed(reply: Json) = reply.optBoolean(confirmation)
}

internal suspend fun Daemon.changeQueue(id: String, message: String, action: QueueAction) =
    rpc(action.request, action.fields(id, message))

internal suspend fun Daemon.subscribeHeartbeats() {
    rpc("heartbeat.live.sync.request", json("args" to Json(), "subscribe" to Json()))
}

internal suspend fun Daemon.listHeartbeats(id: String) =
    agentHeartbeats(readHostSchedules(), id)

// Never apply an action to a rescheduled task or a task reassigned to a different chat.
internal fun verifyHeartbeat(fresh: Json, selected: Json, agent: String) {
    check(fresh.id == selected.id && fresh.str("updatedAt") == selected.str("updatedAt") &&
        agentHeartbeats(listOf(fresh), agent).isNotEmpty()) { ui("计划已更改，请刷新后重试") }
}

internal suspend fun Daemon.changeHeartbeat(id: String, task: Json, op: String, valid: () -> Boolean) {
    require(op in listOf("pause", "resume", "run-once"))
    val fresh = rpc("schedule/inspect", json("scheduleId" to task.id)).obj("schedule")
    check(valid()) { ui("计划已更改，请刷新后重试") }
    verifyHeartbeat(fresh, task, id)
    val reply = rpc("schedule/$op", json("scheduleId" to task.id), 3600000)
    check(reply.obj("schedule").id == task.id) { ui("主机未确认修改") }
}

internal suspend fun Daemon.listBackgroundTasks(id: String, current: () -> Boolean): List<Json>? {
    val reply = rpc("agent.background_work.list.request", json("agentId" to id))
    // A pushed inventory supersedes the in-flight request, even if the old reply is invalid.
    return if (current()) backgroundItems(reply, id) else null
}

internal suspend fun Daemon.stopBackgroundTask(id: String, task: Json) {
    val reply = rpc("agent.background_work.stop.request",
        json("agentId" to id, "itemId" to task.id, "stopToken" to task.str("stopToken")))
    check(reply.str("agentId") == id && reply.str("itemId") == task.id) { ui("主机未确认停止") }
}

internal suspend fun Daemon.providerSubagents(parent: String) =
    rpc("agent.provider_subagents.list.request", json("parentAgentId" to parent), 12000)

internal fun subagentPageFields(parent: String, child: String, cursor: Json?) = json(
    "parentAgentId" to parent,
    "subagentId" to child,
    "direction" to if (cursor == null) "tail" else "before",
    "cursor" to cursor,
    "limit" to if (cursor == null) 80 else 60,
)

internal suspend fun Daemon.subagentTimeline(parent: String, child: String, cursor: Json?) =
    rpc("agent.provider_subagents.timeline.get.request", subagentPageFields(parent, child, cursor), 20000)

internal suspend fun Daemon.detachChild(id: String, server: String, parent: String, allowed: () -> Boolean): Json {
    val fresh = fetchAgent(id)
    check(allowed() && fresh.id == id && fresh.managedChild(server, parent)) { ui("父会话已更改，请刷新重试") }
    val reply = rpc("agent.detach.request", json("agentId" to id))
    check(reply.str("agentId") == id && reply.optBoolean("accepted")) { ui("主机未确认分离") }
    return fresh
}

internal suspend fun Daemon.archiveFinishedChildren(
    parent: String,
    server: String,
    selection: ChildSelection,
    current: () -> ChildSelection,
    valid: () -> Boolean,
    removed: (String, Boolean) -> Unit,
) = archiveChildren(parent, server, selection, current, { type, args ->
    if (!valid()) throw CancellationException()
    rpc(type, args).also { if (!valid()) throw CancellationException() }
}, removed)

// Re-read managed children immediately before each mutation. Unlike the provider batch RPC,
// archive_agent_request has no "only if finished" predicate.
internal suspend fun archiveChildren(
    parent: String,
    server: String,
    selection: ChildSelection,
    current: () -> ChildSelection,
    rpc: suspend (String, Json) -> Json,
    removed: (String, Boolean) -> Unit,
): String {
    var archived = 0
    var failure = ""
    suspend fun attempt(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.message ?: ui("请求失败")
        }
    }
    val ids = selection.provider.intersect(current().provider.toSet())
    if (ids.isNotEmpty()) attempt {
        val reply = rpc(
            "agent.provider_subagents.archive.request",
            json("parentAgentId" to parent, "subagentIds" to JSONArray(ids)),
        )
        require(reply.str("parentAgentId") == parent) { ui("主机返回的父会话不匹配") }
        reply.rows("archived").filter { it.str("archivedAt").isNotBlank() }
            .map { it.str("subagentId") }.intersect(ids).forEach {
                removed(it, false)
                archived++
            }
    }
    for (id in selection.managed) attempt {
        if (id !in current().managed) return@attempt
        val args = json("agentId" to id)
        val fresh = rpc("fetch_agent_request", args).obj("agent")
        if (fresh.id != id || !fresh.managedChild(server, parent) || !fresh.finishedManaged ||
            id !in current().managed) return@attempt
        val reply = rpc("archive_agent_request", json("agentId" to id))
        require(reply.str("agentId") == id && reply.str("archivedAt").isNotBlank()) { ui("主机未确认归档") }
        removed(id, true)
        archived++
    }
    return listOfNotNull(
        ui("已归档 {0} 个", archived),
        if (archived < selection.size) ui("{0} 个未归档", selection.size - archived) else null,
        failure.take(150).ifBlank { null },
    ).joinToString("  ")
}
