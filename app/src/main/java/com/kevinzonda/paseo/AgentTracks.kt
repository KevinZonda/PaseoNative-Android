package com.kevinzonda.paseo

import androidx.compose.runtime.*
import java.time.Instant
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

internal class TrackAccess(info: Json) {
    private val features = info.obj("features")
    private val permissions = info.values("permissions")
    private val legacy = !info.has("permissions")
    private fun allows(permission: String) = legacy || permission in permissions

    private val read = allows("workspace.read")
    private val write = allows("workspace.write")
    val archiveManaged = write || allows("hub.execute")
    val provider = read && features.optBoolean("providerSubagents")
    val archiveProvider = provider && write && features.optBoolean("providerSubagentArchive")
    val detach = write && features.optBoolean("agentDetach")
    val background = read && features.optBoolean("agentBackgroundWork")
    // Feature discovery is host-wide, but an inventory is only available for agents
    // whose provider or daemon has published a background work summary.
    fun canListBackgroundWork(agent: Json) = background && agent.optJSONObject("backgroundWork") != null
    val stop = background && archiveManaged && features.optBoolean("agentBackgroundWorkStop")
    val schedules = allows("automation.manage")
    val live = schedules && features.optBoolean("liveHeartbeats")
}

// Owned by one socket. Only keep the active chat's background inventory and never persist tokens.
internal class AgentTracks {
    var watched = ""
    var work by mutableStateOf<Json?>(null)
        private set
    var heartbeatRevision by mutableIntStateOf(0)
        private set

    fun accept(type: String, payload: Json) {
        when (type) {
            "agent.background_work.update" -> if (watched.isNotEmpty() && payload.str("agentId") == watched)
                work = payload
            "heartbeat.live.update" -> heartbeatRevision++
        }
    }

    fun clearWork() {
        watched = ""
        work = null
    }

    // Every delta invalidates the whole view. A new snapshot also handles missed or scoped deltas.
    suspend fun subscribe(client: Daemon) {
        try {
            client.rpc("heartbeat.live.sync.request", json("args" to Json(), "subscribe" to Json()))
            heartbeatRevision++
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The panel can still read schedule/list and refresh manually.
        }
    }
}

internal fun agentHeartbeats(rows: List<Json>, agentId: String): List<Json> =
    rows.filter {
        val target = it.obj("target")
        target.str("type") == "agent" && target.str("agentId") == agentId &&
            it.id.isNotBlank() && it.str("status") in listOf("active", "paused")
    }.sortedWith(
        compareBy<Json> {
            if (it.str("status") == "active")
                runCatching { Instant.parse(it.str("nextRunAt")) }.getOrNull() ?: Instant.MAX
            else Instant.MAX
        }.thenBy { it.str("createdAt") }.thenBy { it.id }
    )

internal fun backgroundItems(payload: Json, agentId: String): List<Json> {
    require(payload.str("agentId") == agentId) { ui("后台任务与当前会话不匹配") }
    return payload.rows("items").filter { it.id.isNotBlank() && it.str("kind") != "heartbeat" }
}

internal fun Json.stoppable(access: TrackAccess) =
    access.stop && optBoolean("canStop") && str("stopToken").isNotBlank() && str("kind") != "heartbeat"

internal fun Json.parentOn(serverId: String): String {
    val labels = obj("labels")
    val host = labels.str("paseo.parent-server-id").trim()
    if (host.isNotEmpty() && host != serverId) return ""
    return labels.str("paseo.parent-agent-id").trim().takeUnless { it == id }.orEmpty()
}

internal fun Json.managedChild(serverId: String, parentId: String) =
    id.isNotBlank() && parentId.isNotBlank() && parentOn(serverId) == parentId &&
        str("archivedAt").isBlank() && !optBoolean("background") && !optBoolean("internal")

internal val Json.finishedManaged: Boolean
    get() = str("status") in listOf("idle", "closed", "error") &&
        obj("backgroundWork").optInt("count", 0) == 0 && optInt("waitingOn", 0) == 0 &&
        isNull("activeTurn") && !optBoolean("nextTurnPending") && rows("pendingPermissions").isEmpty()

internal val Json.finishedProvider: Boolean
    get() = !optBoolean("marker") && str("archivedAt").isBlank() &&
        str("status") in listOf("completed", "failed", "canceled")

internal data class ChildSelection(val managed: List<String>, val provider: List<String>) {
    val size get() = managed.size + provider.size
}

// The operation belongs to the selected parent, even while its directory is replaced by a detail page.
internal class ChildOperation {
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set

    fun progress(archived: Int, total: Int) {
        message = ui("正在归档…") + "  $archived / $total"
    }

    suspend fun execute(block: suspend () -> String) {
        if (busy) return
        busy = true
        message = ""
        try {
            message = block()
        } catch (e: CancellationException) {
            message = ui("操作失败")
            throw e
        } catch (e: Exception) {
            message = e.message ?: ui("操作失败")
        } finally {
            busy = false
        }
    }
}

internal fun finishedChildren(managed: List<Json>, provider: List<Json>, access: TrackAccess) =
    ChildSelection(
        if (access.archiveManaged) managed.filter { it.finishedManaged }.map { it.id } else emptyList(),
        if (access.archiveProvider) provider.filter { it.finishedProvider }.map { it.id } else emptyList(),
    )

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
