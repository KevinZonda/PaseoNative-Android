package com.kevinzonda.paseo.feature.chat

import androidx.compose.runtime.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.busy
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.composer.PendingFile
import com.kevinzonda.paseo.feature.composer.QueueDraft
import com.kevinzonda.paseo.feature.composer.SendPhase
import com.kevinzonda.paseo.feature.notifications.AlertRoute
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.delay

internal interface ApprovalActions {
    fun pendingApproval(request: Json): String?
    fun permission(request: Json, response: Json)
}

internal class ConversationController(private val model: PaseoModel) : ApprovalActions {
    // Keep pending attachments local to their conversation, never in shared preferences.
    private val filesByChat =
        mutableMapOf<
            Pair<String, String>,
            androidx.compose.runtime.snapshots.SnapshotStateList<PendingFile>,
        >()
    private val queueDrafts = mutableStateMapOf<Conversation, QueueDraft>()

    // Peeking from the directory must not load a draft for every visible tab.
    fun deliveryPhase(key: Conversation): SendPhase? {
        val pending = queueDrafts[key]?.outbox?.pending ?: return null
        return pending.lastOrNull { it.phase == SendPhase.Failed }?.phase
            ?: pending.lastOrNull { it.phase != SendPhase.Sent }?.phase
    }

    internal fun queueDraft(key: Conversation) =
        queueDrafts.getOrPut(key) {
            val text = runCatching { model.storage.load("draft/${key.host}/${key.agent}") }.getOrDefault("")
            QueueDraft(text, mutableStateListOf())
        }

    internal fun hasPendingFiles(agent: String) =
        queueDrafts.any { (key, draft) ->
            key.host == model.active?.uid && key.agent == agent &&
                (draft.files.isNotEmpty() || draft.outbox.unsentFiles > 0)
        }

    internal fun filesFor(key: String) =
        filesByChat.getOrPut(model.active?.uid.orEmpty() to key) { mutableStateListOf() }

    internal fun hasFiles(key: String) =
        filesByChat[model.active?.uid.orEmpty() to key]?.isNotEmpty() == true

    internal fun discardFiles(key: String) {
        filesByChat.remove(model.active?.uid.orEmpty() to key)
    }

    fun forgetAgent(host: String, id: String) {
        filesByChat.remove(host to "agent/$id")
        queueDrafts.keys.removeAll { it.host == host && it.agent == id }
    }

    fun forgetHost(uid: String) {
        filesByChat.keys.removeAll { it.first == uid }
        queueDrafts.keys.removeAll { it.host == uid }
    }

    internal fun archiveWarning(ids: Set<String>) = archiveWarning(model.active?.uid.orEmpty(), ids, queueDrafts)

    internal fun withdrawingFrom(ids: Set<String>) = queueDrafts.any { (key, draft) ->
        key.host == model.active?.uid && key.agent in ids && draft.withdrawing
    }

    private val approving = ApprovalSubmissions()

    override fun pendingApproval(request: Json): String? =
        approving[AlertRoute(model.active?.uid.orEmpty(), model.workspaceId, model.agentId, false, request.id)]

    override fun permission(request: Json, response: Json) {
        if (model.daemon == null || request.id.isBlank() ||
            model.agent?.rows("pendingPermissions")?.none { it.id == request.id } != false
        ) return
        val d = model.daemon ?: return
        val id = model.agentId
        val route = AlertRoute(d.host.uid, model.workspaceId, id, false, request.id)
        model.act {
            approving.submit(route, request.approvalLabel(response)) {
                val fresh = d.fetchAgent(id)
                if (d !== model.daemon || model.agentId != id || model.workspaceId != route.space ||
                    !route.matchesAgent(fresh)
                ) {
                    if (d === model.daemon) model.reloadAgent(id)
                    error(ui("审批已失效，请重新查看"))
                }
                d.send(
                    "agent_permission_response",
                    json("agentId" to id, "requestId" to request.id, "response" to response),
                )
                // send() only enqueues the response. Keep the decision locked while the
                // resolution event or a fresh model.agent snapshot confirms it was processed.
                for (wait in listOf(400L, 1000L, 2000L, 4000L, 8000L, 12000L)) {
                    delay(wait)
                    if (d !== model.daemon || model.agents.none { route.matchesAgent(it) }) return@submit
                    val updated = d.fetchAgent(id)
                    if (d !== model.daemon || model.agents.none { route.matchesAgent(it) }) return@submit
                    if (updated.id == id && !route.matchesAgent(updated)) {
                        model.upsert(updated)
                        return@submit
                    }
                }
                error(ui("主机尚未确认审批，请核对状态后重试"))
            }
        }
    }

    // A screen change must not cancel an in-flight stop or enable a second request.
    private val stopping = mutableStateMapOf<Conversation, Daemon>()

    internal fun isStopping(route: Conversation) = stopping[route]?.let { it === model.daemon } == true

    internal fun stopTask(route: Conversation) {
        val owner = model.selected ?: return
        if (route.host != owner.host.uid || owner.findAgent(route.workspace, route.agent)?.busy != true) return
        model.hostAction(owner) { client ->
            if (stopping[route] === client) return@hostAction
            stopping[route] = client
            try {
                val reply = client.cancelAgent(route.agent)
                if (owner.daemon !== client) return@hostAction
                val updated = reply.takeIf { it.id == route.agent && !it.busy }
                    ?: client.fetchAgent(route.agent)
                if (owner.daemon === client && updated.id == route.agent) model.upsert(updated, owner)
            } finally {
                if (stopping[route] === client) stopping.remove(route)
            }
        }
    }

    fun rename(title: String) = perform { renameAgent(it, title, timeout = 90_000) }
    fun archive() = perform(archive = true) { archiveAgent(it) }
    fun refresh() = perform { refreshAgent(it) }
    fun rewind(messageId: String) = perform { rewindConversation(it, messageId) }

    private fun perform(archive: Boolean = false, action: suspend Daemon.(String) -> Unit) {
        val client = model.daemon ?: return
        val id = model.agentId
        if (id.isBlank()) return
        model.act {
            client.action(id)
            if (model.daemon !== client) return@act
            if (archive) model.removeAgent(id) else model.reloadAgent(id)
        }
    }
}
