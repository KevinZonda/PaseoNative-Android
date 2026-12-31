package com.kevinzonda.paseo.feature.host

import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.chat.ArchiveUndo
import com.kevinzonda.paseo.feature.chat.QuestionDrafts
import com.kevinzonda.paseo.feature.tools.ScheduleResult
import com.kevinzonda.paseo.feature.tools.ScheduleSave
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.HostNavigationProjection
import com.kevinzonda.paseo.navigation.NavigationFilter
import kotlinx.coroutines.*

/** A saved pairing owns its socket, directory stream and retry job even while another host is open. */
internal class HostSession(initial: Host) {
    var host by mutableStateOf(initial)
    // The entire outage shares one clock, across route changes and backoff.
    var disconnectedAt by mutableLongStateOf(connectionClock())
    var manualRetry by mutableStateOf(false)
    var wasOnline by mutableStateOf(false)
    var status by mutableStateOf("正在连接")
    var daemon by mutableStateOf<Daemon?>(null)
    var info by mutableStateOf(Json())
    var spaces by mutableStateOf(emptyList<Json>())
    var scheduleSave by mutableStateOf<ScheduleSave?>(null)
    var tunnelChange by mutableStateOf<HostWrite<Unit>?>(null)
    var projectClone by mutableStateOf<HostWrite<Json>?>(null)
    val questionDrafts = QuestionDrafts()
    val navigationProjection = HostNavigationProjection()
    private var directory by mutableStateOf(emptyList<Json>())
    // Keep the display order and point lookups in the same snapshot. toMap()
    // shares the persistent backing map, including between updates to other IDs.
    private val index = mutableStateMapOf<String, Json>()
    val agentsById get() = index.toMap()
    var agents: List<Json>
        get() = directory
        set(value) {
            questionDrafts.retainPending(value)
            Snapshot.withMutableSnapshot {
                index.clear()
                index.putAll(value.associateBy { it.id })
                directory = value
            }
        }
    // Keep optimistic hides out of the host directory and offline cache.
    val pendingArchives = mutableStateMapOf<String, ArchiveUndo>()
    val hiddenWorkspaces by derivedStateOf {
        pendingArchives.filterValues { it.client === daemon }.keys
    }
    val workspacesById by derivedStateOf { spaces.associateBy { it.id } }
    val foregroundAgents by derivedStateOf {
        val index = workspacesById
        agents.filter { NavigationFilter.All.accepts(it, emptySet(), index[it.str("workspaceId")]) }
    }
    var cachedIds by mutableStateOf(emptySet<String>())
    var directoryTime by mutableLongStateOf(0L)
    var cacheError by mutableStateOf(false)
    var cacheGeneration = 0L
    var pendingDirectory: Job? = null
    var loop: Job? = null
    var wire: Daemon? = null
    var automaticDialStarted: Long? = null
    private var retryWait: CompletableDeferred<Unit>? = null
    private var foregroundCheck: Job? = null
    var refreshing by mutableStateOf(false)
    var refreshSerial = 0
    val directoryEvents = mutableListOf<Pair<String, Json>>()

    // A candidate owns its socket and subscription until the entire first sync succeeds.
    private var candidate by mutableStateOf<HostSession?>(null)

    // Only an automatic retry or a published idle socket can be cancelled. A paired
    // route under test and the first directory sync must finish on the original wire.
    internal val canPark get() = loop?.isActive == true && candidate == null && !manualRetry &&
        !refreshing && pendingArchives.isEmpty() && projectClone?.pending != true &&
        tunnelChange?.pending != true && scheduleSave?.result != ScheduleResult.Pending &&
        (wire == null || automaticDialStarted != null || daemon?.hasPendingWork == false)

    // A route editor can cancel only the unpublished socket that it started. In particular,
    // disposing the editor after a successful switch must never close the new live socket.
    inner class PendingRoute(private val trial: HostSession) {
        val endpoint get() = if (candidate === trial) trial.host.endpoint else null

        fun cancel() {
            if (candidate !== trial) return
            candidate = null
            trial.stop()
        }
    }

    // During automatic retries host.endpoint is the last saved address, not the dial in progress.
    fun canReuseLoop(target: Host, explicit: Boolean) =
        host.sameConnection(target) && loop?.isActive == true && (!explicit || daemon != null)

    // Only wake an existing wait. A foreground event must never be banked for a later outage.
    internal fun wakeRetry() = retryWait?.complete(Unit) == true

    suspend fun awaitRetry(timeout: Long): Boolean {
        val wake = CompletableDeferred<Unit>()
        retryWait = wake
        return try {
            withTimeoutOrNull(timeout) { wake.await() } != null
        } finally {
            if (retryWait === wake) retryWait = null
        }
    }

    fun onForeground(scope: CoroutineScope, verify: suspend (Daemon) -> Boolean) {
        if (loop?.isActive != true) return
        if (wakeRetry()) return
        val current = wire ?: return
        if (foregroundCheck != null) return
        if (daemon !== current) {
            val started = automaticDialStarted ?: return
            if (connectionClock() - started < 3_000) return
        }
        // Install before starting: a socket can already have closed on the network thread.
        val check = scope.launch(start = CoroutineStart.LAZY) {
            if (wire !== current) return@launch
            if (daemon !== current) {
                if (!current.expirePendingHandshake()) foregroundCheck = null
                return@launch
            }
            val healthy = !current.closed.isCompleted && verify(current)
            ensureActive()
            if (daemon !== current || wire !== current) return@launch
            if (healthy && !current.closed.isCompleted) foregroundCheck = null
            else current.close() // The existing connection loop owns teardown and redial.
        }
        foregroundCheck = check
        check.start()
    }

    // A close during verification (including a failed visibility heartbeat) should
    // redial immediately. A healthy check has already cleared its own marker.
    fun cancelForegroundCheck(): Boolean {
        val check = foregroundCheck ?: return false
        foregroundCheck = null
        check.cancel()
        return true
    }

    fun applyAlias(saved: Host) {
        require(host.sameConnection(saved))
        host = host.copy(alias = saved.alias)
        wire?.updateLabels(alias = saved.alias)
    }

    fun testRoute(target: Host): HostSession {
        require(target.uid == host.uid)
        candidate?.stop()
        return HostSession(target).also { candidate = it }
    }

    fun releaseCandidate(session: HostSession) {
        if (candidate === session) candidate = null
    }

    fun acceptsCandidate(session: HostSession, original: Host) =
        candidate === session && host.sameSettings(original) && session.wire?.closed?.isCompleted == false

    fun findAgent(space: String, id: String) =
        agentsById[id]?.takeIf { it.str("workspaceId") == space }

    fun upsert(a: Json) {
        val id = a.id
        if (id.isBlank()) return
        val next = buildList(directory.size + 1) {
            add(a)
            directory.filterNotTo(this) { it.id == id }
            sortByDescending { it.str("updatedAt") }
        }
        questionDrafts.retainPending(next)
        Snapshot.withMutableSnapshot {
            index[id] = a
            directory = next
        }
    }

    fun removeWorkspace(id: String) {
        spaces = spaces.filterNot { it.id == id }
        agents = agents.filterNot { it.str("workspaceId") == id }
    }

    fun stop() {
        candidate?.stop()
        candidate = null
        manualRetry = false
        cancelForegroundCheck()
        retryWait = null
        automaticDialStarted = null
        // A cancelled loop may run its finally block inline. Stop owns this teardown.
        val closing = wire
        wire = null
        loop?.cancel()
        loop = null
        pendingDirectory?.cancel()
        pendingDirectory = null
        closing?.close()
        daemon = null
        refreshing = false
        directoryEvents.clear()
    }
}

// Old installations only authorized automatic reconnection to the last host. Keep the new
// parallel set across app restarts, respecting a deliberate disconnect or a removed pairing.
internal fun startupHosts(hosts: List<Host>, active: String?, enabled: Set<String>?) =
    hosts.filter { it.uid == active || enabled?.contains(it.uid) == true }
        .distinctBy { it.uid }
        .sortedByDescending { it.uid == active }

internal val PaseoModel.foregroundAgents get() = activeSession?.foregroundAgents.orEmpty()
