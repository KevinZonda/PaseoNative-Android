package com.kevinzonda.paseo

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.*
import androidx.core.content.edit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal class NotificationController(private val model: PaseoModel) {
    private val app = model.getApplication<Application>()
    private val alerts = SessionNotifications(app, model.storage)
    private val presence = MobilePresence()
    private var visible by mutableStateOf(false)
    private var canAlert by mutableStateOf(alerts.canReceive())
    private var ticket by mutableStateOf<AlertRoute?>(null)
    private var checking: Job? = null
    private var lastTasks = emptyList<String>()
    private var syncRunning = false
    var tracking by mutableStateOf(model.prefs.getBoolean("tracking", false))
        private set
    private var review by mutableStateOf<AlertRoute?>(null)
    fun reviewFor(agent: Json): String = review?.takeIf {
        model.active?.uid == it.host && it.matchesAgent(agent)
    }?.request.orEmpty()

    private fun focus(): AttentionFocus = when (model.page) {
        Page.Chat -> AttentionFocus(agent = model.agentId)
        Page.Terminal -> AttentionFocus(terminal = model.tabs.terminalId)
        else -> AttentionFocus()
    }

    private fun sendHeartbeat() {
        val daemon = model.daemon ?: return
        presence.focus(focus())
        runCatching { daemon.send("client_heartbeat", presence.heartbeat()) }
            .onFailure { daemon.close() }
    }

    fun visible(value: Boolean) {
        visible = value
        if (value) {
            canAlert = alerts.canReceive()
            if (model.notify && !canAlert) enable(false)
            else if (tracking && !alerts.allowed(SYNC_CHANNEL)) track(false)
        }
        if (presence.visibility(value)) sendHeartbeat()
    }

    fun input() {
        if (presence.input()) sendHeartbeat()
    }

    fun enable(value: Boolean) {
        model.notify = value
        model.prefs.edit { putBoolean("notify", value) }
        canAlert = alerts.canReceive()
        if (!value) {
            ticket = null
            checking?.cancel()
            finishReview()
            alerts.cancel { true }
            track(false)
        }
    }

    fun track(value: Boolean) {
        tracking = value && model.notify && alerts.allowed(SYNC_CHANNEL)
        if (value && !tracking) model.error = "请在系统设置中允许任务进度通知"
        model.prefs.edit { putBoolean("tracking", tracking) }
        if (!tracking) stopSync()
    }

    fun observe(scope: CoroutineScope) {
        scope.launch {
            snapshotFlow { model.daemon to focus() }.collect { sendHeartbeat() }
        }
        scope.launch {
            while (isActive) {
                delay(15_000)
                canAlert = alerts.canReceive()
                sendHeartbeat()
            }
        }
        scope.launch {
            snapshotFlow { model.daemon to (model.notify && canAlert) }
                .collect { (d, allowed) ->
                    if (d != null) {
                        try {
                            d.subscribeAttention(allowed)
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                            if (d === model.daemon) {
                                model.report(e)
                                d.close()
                            }
                        }
                    }
                }
        }
        scope.launch {
            snapshotFlow {
                val permitted = model.notify && tracking && canAlert
                val online = model.daemon != null
                val rows = if (permitted && online) tasks() else emptyList()
                SyncState(permitted, online, visible, rows)
            }.collect { state -> updateSync(state) }
        }
        scope.launch {
            snapshotFlow {
                if (!visible || model.daemon == null || model.uploading || model.sending || model.tabs.submitting) null
                else ticket
            }.collect { route ->
                if (route == null) return@collect
                ticket = null
                follow(route)
            }
        }
        scope.launch {
            snapshotFlow { if (visible) focus() else AttentionFocus() }.collect { current ->
                if (current.agent.isBlank() && current.terminal.isBlank()) return@collect
                alerts.cancel {
                    it.host == model.active?.uid && it.space == model.workspaceId &&
                        it.target == (if (it.terminal) current.terminal else current.agent)
                }
            }
        }
    }

    private data class SyncState(
        val permitted: Boolean,
        val online: Boolean,
        val visible: Boolean,
        val tasks: List<String>,
    )

    private fun tasks(): List<String> = model.agents.asSequence()
        .filter { it.busy && it.rows("pendingPermissions").isEmpty() }
        .map { a ->
            val runningTool = if (a.id == model.agentId)
                model.entries.takeLast(12).lastOrNull {
                    it.type == "tool_call" && it.item.str("status") in listOf("running", "in_progress")
                } else null
            val activity = runningTool?.let { " · " + toolKind(it).label }.orEmpty()
            a.title.replace('\n', ' ').take(60) + activity
        }.toList()

    private fun updateSync(state: SyncState) {
        if (!state.permitted || !alerts.allowed(SYNC_CHANNEL)) return stopSync()
        if (state.online) lastTasks = state.tasks
        if (lastTasks.isEmpty()) return stopSync()
        if (!syncRunning && (!state.visible || !state.online)) return
        syncRunning = true
        TaskSyncService.update(app, TaskProgress(lastTasks, !state.online), state.visible) {
            track(false)
        }
    }

    private fun stopSync() {
        lastTasks = emptyList()
        if (syncRunning) TaskSyncService.update(app, null, false) {}
        syncRunning = false
    }

    fun reset() {
        checking?.cancel()
        review = null
        ticket = null
        stopSync()
    }

    fun removeHost(host: String) = alerts.cancel { it.host == host }

    fun resolved(id: String, request: String) {
        alerts.cancel { it.host == model.active?.uid && !it.terminal && it.target == id &&
            (it.request == request || request.isEmpty()) }
        if (id == model.agentId && request == review?.request) review = null
    }

    fun event(type: String, payload: Json) {
        val d = model.daemon ?: return
        if (!model.notify || !canAlert) return
        val parsed = Attention.parse(type, payload, d.host.uid, model.info.str("serverId"),
            model.agents, model.spaces) ?: return
        val workspace = model.spaces.firstOrNull { it.id == parsed.route.space }
        val location = listOfNotNull(d.host.name, workspace?.title)
            .joinToString(" · ").replace('\n', ' ').take(60)
        val item = parsed.copy(location = location)
        val route = item.route
        val focused = focus()
        if (visible && route.target == (if (route.terminal) focused.terminal else focused.agent)) return
        if (!item.review) {
            runCatching { alerts.show(item) }.onFailure(model::report)
            return
        }
        // Attention messages omit the request id. Never infer an actionable id from preview text.
        model.act {
            val a = d.rpc("fetch_agent_request", json("agentId" to route.target)).obj("agent")
            if (model.daemon !== d || !model.notify || !route.matchesAgent(a) ||
                visible && focus().agent == route.target) return@act
            val pending = a.rows("pendingPermissions")
            if (pending.isEmpty()) return@act
            val request = pending.singleOrNull()?.id.orEmpty()
            alerts.show(item.copy(route = route.copy(request = request)))
        }
    }

    fun receive(intent: Intent) {
        val route = runCatching { alerts.consume(intent) }.getOrNull() ?: return
        if (!model.notify) return
        if (route.host != model.active?.uid) {
            val saved = model.hosts.singleOrNull { it.uid == route.host }
            if (saved != null && !model.sending && !model.uploading && !model.tabs.submitting) {
                model.connect(saved)
                ticket = route
                return
            }
            model.error = "提醒来自其他主机或已失效"
            return
        }
        ticket = route
    }

    private fun follow(route: AlertRoute) {
        val d = model.daemon ?: return
        if (route.host != model.active?.uid) return
        checking?.cancel()
        val origin = Triple(model.page, model.workspaceId, model.agentId)
        checking = model.act {
            val value = if (route.terminal) {
                val workspace = model.spaces.find { it.id == route.space } ?: error("工作区已关闭")
                d.rpc("list_terminals_request",
                    json("workspaceId" to workspace.id, "cwd" to workspace.cwd))
                    .rows("terminals").find(route::matchesTerminal) ?: error("终端已关闭或已移动")
            } else {
                val agent = d.rpc("fetch_agent_request", json("agentId" to route.target)).obj("agent")
                if (!route.matchesAgent(agent)) error("会话已移动或请求已经处理")
                agent
            }
            if (model.daemon !== d || model.active?.uid != route.host || !model.notify ||
                origin != Triple(model.page, model.workspaceId, model.agentId) ||
                model.uploading || model.sending || model.tabs.submitting
            ) return@act
            if (route.terminal) {
                model.home()
                model.workspaceId = route.space
                model.tabs.terminal(value)
            } else {
                model.refreshNotificationAgent(value)
                model.open(value)
                review = route.takeIf { it.request.isNotEmpty() }
            }
        }
    }

    fun finishReview() { review = null }
}
