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
    val cloud = CloudPush(model)
    private val presence = MobilePresence()
    private var visible by mutableStateOf(false)
    private var access by mutableStateOf(alerts.access())
    private val canAlert get() = access == NotificationAccess.Available
    private var attempted by mutableStateOf(model.notify)
    val blockedAccess get() = access.takeIf { attempted && !canAlert }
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
        for (owner in model.connections) {
            val daemon = owner.daemon ?: continue
            presence.focus(if (daemon === model.daemon) focus() else AttentionFocus())
            runCatching { daemon.send("client_heartbeat", presence.heartbeat()) }
                .onFailure { daemon.close() }
        }
    }

    // Called in the socket's own scope. A slow or unsupported subscription on this host
    // must never delay notification changes on the other sockets.
    suspend fun subscribe(owner: HostSession, d: Daemon) = coroutineScope {
        launch { cloud.subscribe(owner, d) { model.notify && canAlert } }
        snapshotFlow { model.notify && canAlert }.collect { allowed ->
            if (owner.daemon !== d) return@collect
            try {
                d.subscribeAttention(allowed)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (d === model.daemon) model.report(e)
                d.close()
            }
        }
    }

    fun visible(value: Boolean) {
        visible = value
        if (value) {
            alerts.refreshChannelNames()
            refreshAccess()
            if (tracking && !alerts.allowed(SYNC_CHANNEL)) track(false)
        }
        if (presence.visibility(value)) sendHeartbeat()
    }

    fun input() {
        if (presence.input()) sendHeartbeat()
    }

    private fun refreshAccess() {
        access = alerts.access()
        if (model.notify && !canAlert) setEnabled(false)
    }

    fun enable(value: Boolean, permissionGranted: Boolean = true) {
        attempted = value
        access = if (permissionGranted) alerts.access() else NotificationAccess.AppBlocked
        setEnabled(value && canAlert)
    }

    private fun setEnabled(value: Boolean) {
        if (value == model.notify) return
        model.notify = value
        model.prefs.edit { putBoolean("notify", value) }
        if (!value) {
            ticket = null
            checking?.cancel()
            finishReview()
            cloud.disableAll()
            alerts.cancel { true }
            track(false)
        }
    }

    fun track(value: Boolean) {
        tracking = value && model.notify && alerts.allowed(SYNC_CHANNEL)
        if (value && !tracking) model.error = ui("请在系统设置中允许任务进度通知")
        model.prefs.edit { putBoolean("tracking", tracking) }
        if (!tracking) stopSync()
    }

    fun observe(scope: CoroutineScope) {
        scope.launch {
            snapshotFlow { Triple(model.connections.map { it.daemon }, model.daemon, focus()) }.collect { sendHeartbeat() }
        }
        scope.launch {
            while (isActive) {
                delay(15_000)
                if (visible) refreshAccess() else access = alerts.access()
                sendHeartbeat()
            }
        }
        scope.launch {
            snapshotFlow {
                val permitted = model.notify && tracking && canAlert
                val online = model.connections.any { it.daemon != null }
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
            snapshotFlow {
                Triple(model.active?.uid, model.workspaceId, if (visible) focus() else AttentionFocus())
            }.collect { (host, workspace, current) ->
                if (current.agent.isBlank() && current.terminal.isBlank()) return@collect
                alerts.cancel { it.isFocused(host, workspace, current) }
            }
        }
    }

    private data class SyncState(
        val permitted: Boolean,
        val online: Boolean,
        val visible: Boolean,
        val tasks: List<String>,
    )

    private fun tasks(): List<String> {
        val hosts = model.connections
        return hosts.flatMap { owner ->
            if (owner.daemon == null) return@flatMap emptyList()
            val prefix = if (hosts.size > 1) owner.host.name.replace('\n', ' ').take(30) + "  " else ""
            owner.foregroundAgents.filter { it.busy && it.rows("pendingPermissions").isEmpty() }.map { a ->
                val runningTool = if (owner.daemon === model.daemon && a.id == model.agentId)
                    model.entries.takeLast(12).lastOrNull {
                        it.type == "tool_call" && it.item.str("status") in listOf("running", "in_progress")
                    } else null
                val activity = runningTool?.let { "  " + toolKind(it).label }.orEmpty()
                prefix + a.title.replace('\n', ' ').take(60) + activity
            }
        }
    }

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

    fun leaveHost() {
        checking?.cancel()
        review = null
        ticket = null
    }

    fun reset() {
        leaveHost()
        stopSync()
    }

    suspend fun removeHost(host: String) {
        cloud.remove(host)
        alerts.cancel { it.host == host }
    }

    fun removeWorkspace(host: String, id: String) =
        alerts.cancel { it.host == host && it.space == id }

    fun resolved(host: String, id: String, request: String) {
        alerts.cancel { it.host == host && !it.terminal && it.target == id &&
            (it.request == request || request.isEmpty()) }
        if (host == review?.host && id == review?.target && request == review?.request) review = null
    }

    fun event(owner: HostSession, type: String, payload: Json) {
        val d = owner.daemon ?: return
        if (!model.notify || !canAlert) return
        val parsed = Attention.parse(type, payload, d.host.uid, owner.info.str("serverId"),
            owner.foregroundAgents, owner.spaces) ?: return
        if (!parsed.route.terminal && owner.agents.any { it.id == parsed.route.target } &&
            owner.foregroundAgents.none { it.id == parsed.route.target }) return
        val workspace = owner.spaces.firstOrNull { it.id == parsed.route.space }
        val location = listOfNotNull(d.host.name, workspace?.title)
            .joinToString("  ").replace('\n', ' ').take(60)
        val item = parsed.copy(location = location)
        val route = item.route
        fun focused() = visible && route.isFocused(model.active?.uid, model.workspaceId, focus())
        if (focused()) return
        if (!item.review) {
            runCatching { alerts.show(item) }.onFailure(model::report)
            return
        }
        // Attention messages omit the request id. Never infer an actionable id from preview text.
        model.hostAction(owner) { socket ->
            val a = socket.rpc("fetch_agent_request", json("agentId" to route.target)).obj("agent")
            if (owner.daemon !== socket || !model.notify || !canAlert || !route.matchesAgent(a) ||
                focused()) return@hostAction
            val pending = a.rows("pendingPermissions")
            if (pending.isEmpty()) return@hostAction
            val request = pending.singleOrNull()?.id.orEmpty()
            alerts.show(item.copy(route = route.copy(request = request)))
        }
    }

    fun receive(intent: Intent) {
        val route = runCatching { alerts.consume(intent) }.getOrNull() ?: return
        if (!model.notify) return
        model.tabletLaunch.cancel()
        if (route.host != model.active?.uid) {
            val saved = model.hosts.singleOrNull { it.uid == route.host }
            if (saved != null && !model.sending && !model.uploading && !model.tabs.submitting) {
                model.connect(saved)
                if (model.active?.uid != route.host) return
                ticket = route
                return
            }
            model.error = ui("提醒来自其他主机或已失效")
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
                val workspace = model.spaces.find { it.id == route.space } ?: error(ui("工作区已关闭"))
                d.rpc("list_terminals_request",
                    json("workspaceId" to workspace.id, "cwd" to workspace.cwd))
                    .rows("terminals").find(route::matchesTerminal) ?: error(ui("终端已关闭或已移动"))
            } else {
                val agent = d.rpc("fetch_agent_request", json("agentId" to route.target)).obj("agent")
                if (!route.matchesAgent(agent)) error(ui("会话已移动或请求已经处理"))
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
