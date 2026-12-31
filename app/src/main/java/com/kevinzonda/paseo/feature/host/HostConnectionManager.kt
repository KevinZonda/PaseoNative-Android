package com.kevinzonda.paseo.feature.host

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import com.kevinzonda.paseo.Page
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.TrackAccess
import com.kevinzonda.paseo.feature.tools.Diagnostics
import com.kevinzonda.paseo.feature.tools.LogStep
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

internal fun retryDelayMs(attempt: Int, background: Boolean): Long =
    (2_000L shl attempt.coerceIn(0, 6)).coerceAtMost(if (background) 120_000L else 32_000L)

internal const val IDLE_GRACE_MS = 20_000L

/** Maintains one retry loop per pairing. Unpublished routes never own the live directory. */
internal class HostConnectionManager(private val model: PaseoModel) {
    private var idleJob: Job? = null
    private val parked = mutableSetOf<HostSession>()

    // Connectivity is a hint. A local daemon can be reachable without validated Internet.
    fun observeNetwork() {
        val manager = model.getApplication<Application>().getSystemService(ConnectivityManager::class.java) ?: return
        val scope = model.viewModelScope
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch { model.pool.values.forEach { it.wakeRetry() } }
            }
        }
        scope.launch {
            // Fall back to timed retries if this device refuses another callback.
            if (runCatching { manager.registerDefaultNetworkCallback(callback) }.isFailure) return@launch
            try {
                awaitCancellation()
            } finally {
                runCatching { manager.unregisterNetworkCallback(callback) }
            }
        }
    }

    fun connect(initial: Host, explicit: Boolean = false): HostSession.PendingRoute? {
        if (!model.canSwitch()) return null
        val firstPairing = explicit && model.active == null && model.hosts.isEmpty() && model.page == Page.Hosts
        val current = model.pool[initial.uid]
        val target = resolveLabels(initial, explicit, current)
        if (current != null && !current.host.sameConnection(target)) {
            if (explicit && current.daemon != null) {
                model.error = ui("正在连接") + " " + target.endpoint.description
                return current.PendingRoute(start(target, explicit = true, testingFor = current))
            }
            if (current === model.selected) model.detach()
        }
        val owner = start(target, explicit = explicit)
        if (owner === model.selected) model.home() else model.select(owner)
        if (firstPairing) model.tabletLaunch.firstPairing()
        if (explicit && owner.daemon == null) model.error = ui("正在连接") + " " + target.endpoint.description
        return null
    }

    // Use the latest verified machine name, even if the form was opened before a status update.
    // Save a local alias immediately only when every connection field already matches storage.
    private fun resolveLabels(target: Host, explicit: Boolean, current: HostSession?): Host {
        val saved = model.hosts.find { it.uid == target.uid && it.sameConnection(target) } ?: return target
        if (!explicit || saved.alias == target.alias) return saved
        val renamed = saved.copy(alias = target.alias)
        val updated = model.hosts.map { if (it.uid == saved.uid) renamed else it }
        model.storage.store(updated)
        model.hosts = updated
        if (current != null && current.host.sameConnection(renamed)) current.applyAlias(renamed)
        return renamed
    }

    fun retry() {
        val owner = model.selected ?: return
        if (owner.daemon == null && !owner.manualRetry) start(owner.host, force = true)
    }

    internal fun onForeground() {
        idleJob?.cancel()
        idleJob = null
        for (owner in model.connections) {
            if (owner in parked && owner.loop == null) start(owner.host)
            else owner.onForeground(model.viewModelScope) { it.verifyForeground() }
        }
        parked.clear()
    }

    internal fun onBackground() {
        for (owner in model.connections) owner.cancelForegroundCheck()
        idleJob?.cancel()
        idleJob = model.viewModelScope.launch {
            delay(IDLE_GRACE_MS)
            // Keep attention subscriptions (including non-selected hosts), uploads,
            // external pickers saving a file and attached terminals alive.
            snapshotFlow {
                if (model.notify || model.submittingAnywhere || model.tabs.creatingTerminal ||
                    model.download != null) emptyList()
                else model.connections.filterNot { it === model.selected && model.page == Page.Terminal }
            }.collectLatest { candidates ->
                // Only outstanding protocol work needs a later check. An idle application
                // with parked sockets has no timers, pings or network-driven reconnects.
                while (true) {
                    var busy = false
                    for (owner in candidates) {
                        if (model.pool[owner.host.uid] !== owner || owner.loop?.isActive != true) continue
                        if (!owner.canPark) {
                            busy = true
                            continue
                        }
                        if (owner.pendingDirectory != null) model.saveDirectory(owner)
                        if (model.selected === owner && owner.daemon != null) model.onWireRetired()
                        parked.add(owner)
                        owner.stop()
                    }
                    if (!busy) break
                    delay(10_000)
                }
            }
        }
    }

    fun start(
        host: Host, force: Boolean = false, explicit: Boolean = false, testingFor: HostSession? = null,
    ): HostSession {
        val old = model.pool[host.uid]
        if (!force && old != null && old.canReuseLoop(host, explicit)) return old
        val owner = testingFor?.testRoute(host) ?: run {
            if (old?.pendingDirectory != null) model.saveDirectory(old)
            old?.stop()
            (old?.takeIf { it.host.sameSettings(host) } ?: HostSession(host)).also { model.pool[host.uid] = it }
        }
        if (force) {
            owner.manualRetry = true
            owner.status = "正在重连"
        }
        val trial = testingFor?.let { Trial(it, model.selected, model.page) }
        val loop = ConnectionLoop(owner, old != null, trial)
        owner.loop = model.viewModelScope.launch { loop.run(this, host.endpoint.takeIf { explicit }) }
        return owner
    }

    private data class Trial(val live: HostSession, val origin: HostSession?, val page: Page)

    private fun socket(owner: HostSession, target: Host, scope: CoroutineScope): Daemon {
        lateinit var c: Daemon
        c = Daemon(
            target,
            { type, p -> scope.launch {
                if (owner.wire === c) {
                    if (model.pool[target.uid] === owner) model.onEvent(owner, type, p)
                    else if (type == "agent_update" || type == "agent_deleted" ||
                        type == "workspace_update" || type == "project.update")
                        owner.directoryEvents.add(type to p)
                }
            } },
            { slot, data, opcode ->
                scope.launch { if (model.daemon === c) model.terminalSink?.invoke(slot, data, opcode) }
            },
        )
        return c
    }

    private suspend fun validateTrial(owner: HostSession, trial: Trial, c: Daemon, hello: Json, previous: Host): Boolean {
        // Do not consume another invitation on a second dial. Promote this socket in place.
        c.subscribeSession()
        owner.spaces = model.fetchPages(c, true, true, hello)
        owner.agents = model.fetchPages(c, false, true, hello)
        currentCoroutineContext().ensureActive()
        if (model.selected !== trial.origin || model.page != trial.page || !model.canSwitch()) return false
        check(model.pool[previous.uid] === trial.live && trial.live.acceptsCandidate(owner, previous) &&
            model.hosts.any { it.sameSettings(previous) })
        return true
    }

    private fun saveAuthenticated(owner: HostSession, saved: Host, hello: Json) {
        if (saved !in model.hosts) {
            val updated = listOf(saved) + model.hosts.filterNot { it.uid == saved.uid }
            model.storage.store(updated)
            model.hosts = updated
        }
        owner.host = saved
        owner.info = hello
    }

    private fun promote(owner: HostSession, live: HostSession) {
        live.releaseCandidate(owner)
        if (live.pendingDirectory != null) model.saveDirectory(live)
        owner.cachedIds = live.cachedIds
        model.pool[owner.host.uid] = owner
        model.select(owner)
        live.stop()
        owner.directoryEvents.toList().forEach { (type, p) -> model.onEvent(owner, type, p) }
        owner.directoryEvents.clear()
        model.reconcileDirectory(owner)
        model.error = ui("连接成功")
    }

    private fun resumeForeground(owner: HostSession) {
        model.saveDirectory(owner)
        owner.status = "已连接"
        if (model.selected !== owner) return
        model.rich.refused = false
        if (model.agent != null) model.watch(model.agentId) else if (model.agentId.isNotEmpty()) model.home()
        model.loadProviders()
    }

    private fun retire(owner: HostSession, c: Daemon, online: Boolean): Boolean {
        c.close()
        if (owner.wire !== c) return false
        owner.automaticDialStarted = null
        val retryImmediately = owner.cancelForegroundCheck()
        if (owner.pendingDirectory != null) model.saveDirectory(owner)
        if (model.selected === owner) model.onWireRetired()
        if (online) owner.disconnectedAt = connectionClock()
        owner.daemon = null
        owner.wire = null
        owner.refreshing = false
        owner.directoryEvents.clear()
        return retryImmediately
    }

    private inner class ConnectionLoop(
        private val owner: HostSession,
        private val hadSession: Boolean,
        private var trial: Trial?,
    ) {
        private val uid = owner.host.uid
        private var previous: Host? = null
        private var retry = 0

        suspend fun run(scope: CoroutineScope, first: Endpoint?) {
            if (trial == null && owner.directoryTime == 0L && model.hosts.any { it.uid == uid })
                model.restoreDirectory(owner)
            // A newly entered path must succeed on its own before it can become a fallback.
            previous = model.hosts.find { it.uid == uid && !it.sameSettings(owner.host) }
            var attempts = owner.host.dialOrder(first).iterator()
            var automatic = first == null && !owner.manualRetry
            while (scope.isActive) {
                val route = attempts.next()
                val base = owner.host
                val target = if (base.endpoint == route) base else base.withRoute(route)
                val c = socket(owner, target, scope)
                owner.wire = c
                var online = false
                val retryImmediately: Boolean
                try {
                    owner.status = if (owner.manualRetry || retry > 0 || owner.wasOnline) "正在重连" else "正在连接"
                    Diagnostics.record(if (route.relay) LogStep.Relay else LogStep.Direct)
                    val quickAttempt = !route.relay && attempts.hasNext() && previous == null
                    // Never interrupt a route trial, manual pairing, or the directory sync
                    // following a successful handshake.
                    if (automatic && trial == null && previous == null && model.hosts.any { it.uid == uid })
                        owner.automaticDialStarted = connectionClock()
                    val hello = withContext(Dispatchers.IO) {
                        if (quickAttempt) withTimeout(5000) { c.connect() } else c.connect()
                    }
                    owner.automaticDialStarted = null
                    if (!publish(c, hello)) break
                    owner.wasOnline = true
                    owner.daemon = c
                    owner.manualRetry = false
                    online = true
                    Diagnostics.record(LogStep.Connected)
                    if (TrackAccess(hello).live) scope.launch { c.tracks.subscribe(c) }
                    retry = 0
                    resumeForeground(owner)
                    coroutineScope {
                        launch { model.notices.subscribe(owner, c) }
                        throw c.closed.await()
                    }
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    Diagnostics.record(if (online) LogStep.Lost else LogStep.Failed, failure = e)
                    val edited = previous != null
                    if (!shouldRetry(e)) break
                    automatic = true
                    if (edited) {
                        attempts = owner.host.dialOrder().iterator()
                        continue
                    }
                } finally {
                    trial?.live?.releaseCandidate(owner)
                    retryImmediately = retire(owner, c, online)
                }
                if (online) attempts = owner.host.dialOrder().filterNot { it.url == route.url }.iterator()
                if (!attempts.hasNext()) {
                    owner.manualRetry = false
                    if (retryImmediately || owner.awaitRetry(retryDelayMs(retry, idleJob != null)))
                        retry = 0
                    else retry++
                    attempts = owner.host.dialOrder().iterator()
                }
            }
        }

        private suspend fun publish(c: Daemon, hello: Json): Boolean {
            val pending = trial
            if (pending != null && !validateTrial(owner, pending, c, hello, checkNotNull(previous))) return false
            val saved = if (pending == null) c.host else c.updateLabels(cachedHostname = pending.live.host.hostname)
            saveAuthenticated(owner, saved, hello)
            previous = null
            if (pending != null) {
                trial = null
                promote(owner, pending.live)
            } else {
                model.rememberHosts()
                c.subscribeSession()
                model.refresh(c, true)
            }
            return true
        }

        private fun shouldRetry(e: Throwable): Boolean {
            owner.status = if (e is Refused) "连接被拒绝" else "连接中断"
            val pending = trial
            val rollback = previous
            if (pending != null || rollback != null) {
                val origin = if (pending == null) owner else pending.origin
                if (model.selected === origin)
                    model.error = if (e is Refused) e.message ?: ui("连接被拒绝")
                        else ui("新连接未保存，已保留原有配置")
                if (pending != null) return false
                // Discard the unsaved edit, including any ticket or password it carried.
                owner.host = checkNotNull(rollback)
                previous = null
                if (e is Refused && model.selected === owner) model.rich.refused = true
                if (hadSession && e !is Refused) return true
                owner.manualRetry = false
                return false
            }
            if (model.selected === owner && e is Refused) model.rich.refused = true
            val removed = model.hosts.none { it.uid == uid }
            if (e !is Refused && !removed) return true
            owner.manualRetry = false
            if (model.selected === owner)
                model.error = if (e is TimeoutCancellationException) ui("连接超时") else e.message ?: ui("无法连接")
            else if (removed) model.pool.remove(uid)
            return false
        }
    }
}
