package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

enum class Page {
    Home,
    Chat,
    NewChat,
    Hosts,
    Settings,
    Files,
    Git,
    Terminal,
    Schedules,
    Plugins,
    Commands,
    Search,
    Archive,
    Usage,
    Scripts,
}

val Json.id
    get() = str("id")
val Json.title
    get() = str("title", str("name", str("provider", "未命名")))
val Json.cwd
    get() = str("workspaceDirectory", str("cwd"))
val Json.busy
    get() = str("status") in listOf("running", "initializing", "starting")

class PaseoModel(app: Application) : AndroidViewModel(app) {
    val storage = Storage(app)
    internal val rich = RichResources(app, storage)
    val prefs = storage.prefs
    var error by mutableStateOf("")
    var hosts by
        mutableStateOf(
            runCatching { storage.hosts() }
                .onFailure { error = "无法打开已保存的主机" }
                .getOrDefault(emptyList())
        )
    var active by mutableStateOf<Host?>(null)
    var daemon by mutableStateOf<Daemon?>(null)
        private set

    var status by mutableStateOf("未连接")
    var info by mutableStateOf(Json())
    var agents by mutableStateOf(listOf<Json>())
    var spaces by mutableStateOf(listOf<Json>())
    var reports by mutableStateOf(listOf<Json>())
    var providers by mutableStateOf(listOf<Json>())
    var forkContext by mutableStateOf<Json?>(null)
    var insertText by mutableStateOf("")
    internal val tabs = WorkspaceTabs(this)
    // Keep pending attachments local to their conversation, never in shared preferences.
    private val filesByChat =
        mutableMapOf<
            Pair<String, String>,
            androidx.compose.runtime.snapshots.SnapshotStateList<PendingFile>,
        >()
    private val queueDrafts = mutableMapOf<Conversation, QueueDraft>()

    internal fun queueDraft(key: Conversation) =
        queueDrafts.getOrPut(key) {
            val text = runCatching { storage.load("draft/${key.host}/${key.agent}") }.getOrDefault("")
            QueueDraft(text, mutableStateListOf())
        }

    internal fun hasPendingFiles(agent: String) =
        queueDrafts.any { (key, draft) ->
            key.host == active?.uid && key.agent == agent && draft.files.isNotEmpty()
        }

    internal fun filesFor(key: String) =
        filesByChat.getOrPut(active?.uid.orEmpty() to key) { mutableStateListOf() }

    internal fun discardFiles(key: String) {
        filesByChat.remove(active?.uid.orEmpty() to key)
    }

    internal val sentDocuments = SentDocuments()
    var uploading by mutableStateOf(false)
    var chatPosition = 0 to 0
    var jumpTo by mutableStateOf("")
    var agentId by mutableStateOf("")
    var workspaceId by mutableStateOf("")
    val agent
        get() = agents.find { it.id == agentId }

    val space
        get() = spaces.find { it.id == workspaceId }

    var entries by mutableStateOf(listOf<Entry>())
    var older by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var paging by mutableStateOf(false)
    var sending by mutableStateOf(false)
    var page by mutableStateOf(Page.Home)
    var previous by mutableStateOf(Page.Home)
    val subagents = Subagents()
    internal val explorer = ExplorerHistory()
    var darkTone by mutableIntStateOf(prefs.getInt("darkTone", 0))
    var theme by mutableIntStateOf(prefs.getInt("theme", 0))
    var glass by mutableIntStateOf(prefs.getInt("glass", 1))
    var font by mutableFloatStateOf(prefs.getFloat("font", 16f))
    var motion by mutableStateOf(prefs.getBoolean("motion", true))
    var notify by mutableStateOf(prefs.getBoolean("notify", false))
    var terminalSink: ((Int, ByteArray, Boolean) -> Unit)? = null
    private var connectionJob: Job? = null
    private var session = SupervisorJob()
    private val scope
        get() = CoroutineScope(session + Dispatchers.Main.immediate)

    private var selection: Job? = null
    private var timeline = Timeline()
    private var subscription: String? = null
    private var publishJob: Job? = null
    private val watchLock = Mutex()
    private var refreshSerial = 0
    private var wire: Daemon? = null
    private val history = mutableListOf<Page>()

    private val cache =
        OfflineStore(java.io.File(app.noBackupFilesDir, "offline-v1"), storage.cipher)
    private val cacheWrites = CoroutineScope(SupervisorJob() + cacheIO)
    private var generation = 0L
    private var pendingDirectory: Job? = null
    private var pendingHistory: Job? = null
    private var openedKey: Conversation? = null
    private val directoryEvents = mutableListOf<Pair<String, Json>>()
    private var refreshing = false
    var cachedIds by mutableStateOf(emptySet<String>())
        private set

    var directoryTime by mutableLongStateOf(0L)
        private set

    var messageTime by mutableLongStateOf(0L)
        private set

    var cacheError by mutableStateOf(false)
        private set

    internal var restoreSpot by mutableStateOf<ReadingSpot?>(null)
    private var lastSpot: ReadingSpot? = null

    // Reads, snapshots, eviction and removals are serialized across host switches. Never let
    // a callback from a previous connection repaint an unrelated directory.
    private fun writeCache(host: String, operation: () -> Set<String>?) {
        val token = generation
        cacheWrites.launch {
            val outcome = runCatching { operation() }
            withContext(Dispatchers.Main.immediate) {
                if (generation != token || host != active?.uid) return@withContext
                outcome
                    .onSuccess { ids -> if (ids != null) cachedIds = ids }
                    .onFailure { cacheError = true }
            }
        }
    }

    private suspend fun restoreDirectory(uid: String) {
        val token = generation
        val result = runCatching {
            withContext(cacheIO) {
                val data = cache.loadDirectory(uid) ?: return@withContext null
                data to cache.cached(uid, data.agents)
            }
        }
        currentCoroutineContext().ensureActive()
        if (token != generation || active?.uid != uid || daemon != null) return
        val (data, ids) = result.onFailure { cacheError = true }.getOrNull() ?: return
        spaces = data.work
        agents = data.agents
        cachedIds = ids
        directoryTime = data.time
        workspaceId = spaces.firstOrNull()?.id.orEmpty()
        tabs.reconcile(false)
    }

    private fun saveDirectory() {
        val uid = active?.uid ?: return
        if (daemon == null) return
        pendingDirectory?.cancel()
        pendingDirectory = null
        val data = Directory(spaces, agents)
        directoryTime = data.time
        writeCache(uid) { cache.saveDirectory(uid, data) }
    }

    private fun directoryChanged() {
        if (daemon == null || pendingDirectory != null || refreshing) return
        pendingDirectory = scope.launch {
            delay(300)
            pendingDirectory = null
            saveDirectory()
        }
    }

    private fun saveHistory() {
        pendingHistory?.cancel()
        pendingHistory = null
        val key = openedKey ?: return
        val history = sentDocuments.cached(timeline.history() ?: return)
        if (agent?.id != key.agent || workspaceId != key.workspace) return
        messageTime = history.savedAt
        val list = agents
        writeCache(key.host) {
            cache.saveHistory(key, history)
            cache.cached(key.host, list)
        }
    }

    private fun scheduleSave() {
        if (pendingHistory != null) return
        pendingHistory = scope.launch {
            delay(700)
            pendingHistory = null
            saveHistory()
        }
    }

    internal fun savePosition(id: String, spot: ReadingSpot?) {
        val key = openedKey ?: return
        if (key.agent != id || entries.isEmpty() || spot == lastSpot) return
        lastSpot = spot
        writeCache(key.host) {
            cache.saveSpot(key, spot)
            null
        }
    }

    private fun purge(uid: String) {
        explorer.forget(uid)
        rich.cache.invalidate()
        if (rich.link?.uid == uid) rich.link = null
        cacheWrites.launch {
            val filesCleared = runCatching { rich.cache.clear(uid) }.isSuccess
            val success = runCatching { cache.clear(uid) }.isSuccess && filesCleared
            withContext(Dispatchers.Main.immediate) {
                if (!success) error = "无法清除缓存，请检查设备存储"
            }
        }
    }

    fun clearCache() {
        val uid = active?.uid ?: return
        forgetNavigationHost(this, uid)
        subagents.clear()
        generation++
        pendingDirectory?.cancel()
        pendingDirectory = null
        pendingHistory?.cancel()
        pendingHistory = null
        cachedIds = emptySet()
        cacheError = false
        directoryTime = 0
        messageTime = 0
        if (daemon == null) {
            home()
            agents = emptyList()
            spaces = emptyList()
            workspaceId = ""
        }
        purge(uid)
    }

    internal fun removeAgent(id: String) {
        notices.resolved(id, "")
        tabs.removeAgent(id)
        discardFiles("agent/$id")
        agents = agents.filterNot { it.id == id }
        if (agentId == id) home()
        if (!refreshing) saveDirectory()
    }

    private companion object {
        val cacheIO = Dispatchers.IO.limitedParallelism(1)
    }

    internal val notices = NotificationController(this)

    init {
        notices.observe(viewModelScope)
        hosts.find { it.uid == prefs.getString("host", null) }?.let { connect(it) }
    }

    fun navigate(to: Page) {
        if (
            daemon == null &&
                to !in listOf(Page.Home, Page.Chat, Page.Search, Page.Settings, Page.Hosts)
        ) {
            error = "请先连接主机"
            return
        }
        if (to == Page.NewChat) {
            tabs.newDraft()
            return
        }
        if (to == Page.Terminal) {
            tabs.showTerminals()
            return
        }
        if (to == page) return
        if (to == Page.Home || to == Page.Chat) history.clear() else history.add(page)
        if (to != Page.NewChat) forkContext = null
        previous = page
        page = to
    }

    internal fun enterWorkspacePage(to: Page) {
        if (agentId.isNotBlank()) {
            clearSelection()
            replaceSubscription("")
        }
        history.clear()
        forkContext = null
        previous = page
        page = to
    }

    fun back() {
        if (page == Page.NewChat || page == Page.Terminal) {
            tabs.back()
            return
        }
        if (page == Page.Chat) {
            home()
            return
        }
        forkContext = null
        page = history.removeLastOrNull() ?: Page.Home
    }

    fun home() {
        navigate(Page.Home)
        clearSelection()
        replaceSubscription("")
    }

    private fun clearSelection() {
        subagents.clear()
        if (pendingHistory != null) saveHistory()
        openedKey = null
        messageTime = 0
        lastSpot = null
        restoreSpot = null
        selection?.cancel()
        publishJob?.cancel()
        chatPosition = 0 to 0
        jumpTo = ""
        sentDocuments.clear()
        uploading = false
        insertText = ""
        agentId = ""
        entries = emptyList()
        older = false
        loading = false
        paging = false
        timeline = Timeline()
    }

    fun report(e: Throwable) {
        if (e is TimeoutCancellationException) error = "请求超时"
        if (e !is CancellationException) error = e.message?.take(260) ?: "请求失败"
    }

    fun act(task: suspend () -> Unit): Job = scope.launch {
        try {
            task()
        } catch (e: Exception) {
            report(e)
        }
    }

    fun client() = daemon ?: throw IOException("尚未连接到主机")

    private fun reset() {
        rich.link = null
        rich.refused = false
        if (pendingDirectory != null) saveDirectory()
        pendingDirectory?.cancel()
        pendingDirectory = null
        refreshing = false
        directoryEvents.clear()
        generation++
        directoryTime = 0
        cachedIds = emptySet()
        cacheError = false
        notices.reset()
        connectionJob?.cancel()
        session.cancel()
        session = SupervisorJob()
        wire?.close()
        wire = null
        daemon = null
        subscription = null
        terminalSink = null
        sending = false
        clearSelection()
        workspaceId = ""
        agents = emptyList()
        spaces = emptyList()
        reports = emptyList()
        providers = emptyList()
        info = Json()
        error = ""
        status = "未连接"
        tabs.detach()
        active = null
        navigate(Page.Home)
    }

    fun disconnect() {
        reset()
        prefs.edit().remove("host").apply()
    }

    fun removeHost(host: Host) {
        notices.removeHost(host.uid)
        filesByChat.keys.removeAll { it.first == host.uid }
        queueDrafts.keys.removeAll { it.host == host.uid }
        if (host.uid == active?.uid) disconnect()
        forgetNavigationHost(this, host.uid)
        hosts = hosts.filterNot { it.uid == host.uid }
        storage.store(hosts)
        purge(host.uid)
        prefs.edit().remove("fold/" + host.uid).apply()
        prefs.all.keys
            .filter { it.startsWith("draft/${host.uid}/") }
            .forEach { storage.save(it, "") }
    }

    fun connect(initial: Host) {
        reset()
        active = initial
        tabs.attach(initial.uid)
        status = "正在连接"
        connectionJob = viewModelScope.launch {
            if (hosts.any { it.uid == initial.uid }) {
                prefs.edit().putString("host", initial.uid).apply()
                restoreDirectory(initial.uid)
            }
            var retry = 0
            while (isActive) {
                val target = active ?: break
                lateinit var c: Daemon
                c =
                    Daemon(
                        target,
                        { type, p -> launch { if (wire === c) onEvent(type, p) } },
                        { slot, data, restore ->
                            launch { if (wire === c) terminalSink?.invoke(slot, data, restore) }
                        },
                    )
                wire = c
                try {
                    status = if (retry > 0) "正在重连" else "正在连接"
                    val hello = withContext(Dispatchers.IO) { c.connect() }
                    val saved =
                        target.copy(
                            endpoint = target.endpoint.copy(id = hello.str("serverId"), invite = "")
                        )
                    active = saved
                    hosts = listOf(saved) + hosts.filterNot { it.uid == saved.uid }
                    storage.store(hosts)
                    prefs.edit().putString("host", saved.uid).apply()
                    info = hello
                    subscription = null
                    c.subscribeSession()
                    refresh(c, true)
                    rich.refused = false
                    daemon = c
                    if (TrackAccess(hello).live) launch { c.tracks.subscribe(c) }
                    saveDirectory()
                    retry = 0
                    status = "已连接"
                    if (agent != null) watch(agentId) else if (agentId.isNotEmpty()) home()
                    loadProviders()
                    throw c.closed.await()
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    status = if (e is Refused) "连接被拒绝" else "连接中断"
                    if (e is Refused) rich.refused = true
                    if (e is Refused || (target.uid !in hosts.map { it.uid } && retry == 0)) {
                        error =
                            if (e is TimeoutCancellationException) "连接超时" else e.message ?: "无法连接"
                        break
                    }
                } finally {
                    c.close()
                    if (wire === c) {
                        if (pendingDirectory != null) saveDirectory()
                        if (pendingHistory != null) saveHistory()
                        daemon = null
                        wire = null
                    }
                }
                retry++
                delay((1000L shl retry.coerceAtMost(4)))
            }
        }
    }

    fun retry() {
        active?.let { connect(it) }
    }

    suspend fun refresh(c: Daemon = client(), subscribe: Boolean = false) {
        val serial = ++refreshSerial
        refreshing = true
        try {
            val work = fetchPages(c, true, subscribe)
            val list = fetchPages(c, false, subscribe)
            if (c !== wire || serial != refreshSerial) return
            spaces = work
            agents = list
            tabs.reconcile(true)
        } finally {
            if (c === wire && serial == refreshSerial) {
                refreshing = false
                val pending = directoryEvents.toList()
                directoryEvents.clear()
                pending.forEach { (type, p) -> onEvent(type, p) }
                if (agentId.isNotBlank()) {
                    val current = agent
                    if (current == null) home()
                    else if (workspaceId != current.str("workspaceId")) {
                        workspaceId = current.str("workspaceId")
                        tabs.agent(current)
                        if (daemon === c) watch(agentId)
                    }
                } else if (space == null && page != Page.NewChat && page != Page.Terminal)
                    workspaceId = spaces.firstOrNull()?.id.orEmpty()
                if (daemon === c) saveDirectory()
            }
        }
    }

    private suspend fun fetchPages(c: Daemon, work: Boolean, subscribe: Boolean): List<Json> {
        val set = linkedMapOf<String, Json>()
        var cursor: String? = null
        do {
            val params =
                json(
                    "page" to json("limit" to 200, "cursor" to cursor),
                    "sort" to
                        JSONArray()
                            .put(
                                json(
                                    "key" to if (work) "activity_at" else "updated_at",
                                    "direction" to "desc",
                                )
                            ),
                )
            if (!work) params.put("scope", "active") else params.put("includeBackground", false)
            if (subscribe && cursor == null) params.put("subscribe", Json())
            val page =
                c.rpc(if (work) "fetch_workspaces_request" else "fetch_agents_request", params)
            val before = set.size
            page.rows("entries").forEach { row ->
                val value = if (work) row else row.obj("agent")
                if (value.id.isNotEmpty()) set[value.id] = value
            }
            cursor =
                page.obj("pageInfo").str("nextCursor").takeIf {
                    it.isNotEmpty() && set.size > before
                }
        } while (cursor != null)
        return set.values.toList()
    }

    fun loadProviders(cwd: String? = null) = act {
        val c = client()
        val result = c.rpc("get_providers_snapshot_request", json("cwd" to cwd))
        if (c === daemon) providers = result.rows("entries")
    }

    internal fun refreshNotificationAgent(a: Json) = upsert(a)

    private fun upsert(a: Json) {
        if (a.id.isBlank()) return
        if (a.str("archivedAt").isNotBlank()) {
            removeAgent(a.id)
            return
        }
        directoryChanged()
        agents =
            (listOf(a) + agents.filterNot { it.id == a.id }).sortedByDescending {
                it.str("updatedAt")
            }
    }

    fun reloadAgent(id: String) = act {
        val c = client()
        val result = c.rpc("fetch_agent_request", json("agentId" to id))
        if (c === daemon) upsert(result.obj("agent"))
    }

    private fun onEvent(type: String, p: Json) {
        if (refreshing && (type == "agent_update" || type == "workspace_update")) {
            directoryEvents.add(type to p)
            return
        }
        val id = p.str("agentId")
        when (type) {
            "terminal_stream_exit" -> tabs.exited(p.str("terminalId"))
            "agent.provider_subagents.update" -> subagents.accept(p)
            "agent.background_work.update", "heartbeat.live.update" -> daemon?.tracks?.accept(type, p)
            "checkout_diff_update" -> explorer.feed?.accept(p)
            "usage.list_reports.update" -> {
                val report = p.obj("report")
                reports = reports.filterNot { it.id == report.id } + report
            }
            "agent_update" ->
                if (p.str("kind") == "remove") {
                    removeAgent(id)
                } else upsert(p.obj("agent"))
            "workspace_update" -> {
                directoryChanged()
                val w = p.obj("workspace")
                if (p.str("kind") == "remove") {
                    spaces = spaces.filterNot { it.id == p.id }
                    agents = agents.filterNot { it.str("workspaceId") == p.id }
                    if (workspaceId == p.id) home()
                    saveDirectory()
                } else if (w.id.isNotBlank())
                    spaces = listOf(w) + spaces.filterNot { it.id == w.id }
            }
            "agent_permission_request", "agent_permission_resolved" -> {
                if (type == "agent_permission_resolved")
                    notices.resolved(id, p.str("requestId"))
                if (daemon != null) reloadAgent(id)
            }
            "agent_attention_required", "terminal_attention_required" -> notices.event(type, p)
            "providers_snapshot_update" ->
                if (p.rows("entries").isNotEmpty()) providers = p.rows("entries")
            "agent.timeline.replacement" -> if (id == agentId && daemon != null) watch(id, true)
            "agent_stream" ->
                if (id == agentId && daemon != null) {
                    if (!timeline.delta(p)) {
                        watch(id)
                        return
                    }
                    if (!loading && publishJob?.isActive != true)
                        publishJob = act {
                            delay(40)
                            publish()
                        }
                    if (
                        p.obj("event").str("type") in
                            listOf("turn_completed", "turn_failed", "turn_canceled")
                    )
                        reloadAgent(id)
                }
        }
    }

    private fun publish(immediate: Boolean = false) {
        entries = timeline.snapshot()
        older = timeline.cursor != null
        if (immediate) saveHistory() else scheduleSave()
    }

    fun open(a: Json) {
        if (active == null) return
        if (a.id.isBlank()) return
        if (a.id != agentId) clearSelection()
        if (agents.none { it.id == a.id }) {
            if (daemon == null) return
            upsert(a)
            saveDirectory()
        }
        agentId = a.id
        tabs.agent(a)
        workspaceId = a.str("workspaceId")
        navigate(Page.Chat)
        watch(a.id)
        if (daemon == null) return
        if (a.optBoolean("requiresAttention"))
            act {
                client()
                    .send("clear_agent_attention", json("agentId" to a.id, "requestId" to uuid()))
            }
        loadProviders(a.cwd)
    }

    private fun replaceSubscription(id: String) = act { subscribe(id) }

    private suspend fun subscribe(id: String) = watchLock.withLock {
        val c = daemon ?: return@withLock
        if (agentId != id) return@withLock
        val old = subscription
        val ids = JSONArray()
        if (id.isNotEmpty()) ids.put(id)
        val response = c.rpc("agent.timeline.set_subscription.request", json("agentIds" to ids))
        if (c !== daemon) return@withLock
        subscription = response.str("subscriptionId")
        if (!old.isNullOrBlank() && subscription != old)
            act { c.rpc("subscription.release.request", json("subscriptionId" to old)) }
    }

    private suspend fun catchUp(
        c: Daemon,
        id: String,
        history: History,
        target: Timeline,
    ): Boolean {
        var current = history.checkpoint
        val pages = mutableListOf<Json>()
        do {
            val page =
                c.rpc(
                    "fetch_agent_timeline_request",
                    json(
                        "agentId" to id,
                        "direction" to "after",
                        "cursor" to json("epoch" to history.epoch, "seq" to current),
                        "limit" to 100,
                        "projection" to "projected",
                    ),
                )
            if (
                page.optBoolean("reset") ||
                    page.optBoolean("gap") ||
                    page.optBoolean("staleCursor") ||
                    page.str("epoch") != history.epoch
            )
                return false
            pages.add(page)
            if (!page.optBoolean("hasNewer")) break
            val next = page.obj("endCursor").optLong("seq")
            if (next <= current || pages.size >= 20) return false
            current = next
        } while (true)
        return target.catchUp(history, pages)
    }

    fun watch(id: String, fresh: Boolean = false) {
        val uid = active?.uid ?: return
        if (id.isBlank() || id != agentId) return
        val key = Conversation(uid, workspaceId, id)
        val first = openedKey != key
        if (first && openedKey != null) {
            entries = emptyList()
            messageTime = 0
            older = false
        }
        val prior = if (first) null else timeline.history()
        if (pendingHistory != null) saveHistory()
        openedKey = key
        selection?.cancel()
        publishJob?.cancel()
        val target = Timeline()
        timeline = target
        loading = true
        paging = false
        val token = generation
        val c = daemon
        selection = act {
            var saved = prior
            var committed = false
            try {
                if (saved == null) {
                    val read = runCatching {
                        withContext(cacheIO) {
                            cache.loadHistory(key) to
                                if (first) runCatching { cache.loadSpot(key) }.getOrNull() else null
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    if (target !== timeline) return@act
                    if (token == generation) {
                        val pair = read.onFailure { cacheError = true }.getOrNull()
                        saved = pair?.first
                        if (saved != null) {
                            sentDocuments.restore(saved)
                            entries = saved.entries
                            messageTime = saved.savedAt
                            older = saved.older != null
                            if (first) {
                                restoreSpot = pair?.second
                                lastSpot = restoreSpot
                            }
                        }
                    }
                }
                if (c == null || daemon !== c || target !== timeline) return@act
                subscribe(id)
                if (daemon !== c || target !== timeline) return@act
                // Keep stale rows rendered until the complete response and racing deltas agree.
                val caught =
                    !fresh &&
                        saved != null &&
                        saved.epoch.isNotEmpty() &&
                        catchUp(c, id, saved, target)
                if (!caught) {
                    val result =
                        c.rpc(
                            "fetch_agent_timeline_request",
                            json(
                                "agentId" to id,
                                "direction" to "tail",
                                "limit" to 80,
                                "projection" to "projected",
                            ),
                        )
                    if (target !== timeline || daemon !== c) return@act
                    if (!target.replace(result)) {
                        watch(id, true)
                        return@act
                    }
                }
                if (daemon === c && target === timeline) {
                    committed = true
                    publish(true)
                }
            } finally {
                if (target === timeline) {
                    if (!committed) {
                        val known = saved
                        if (known != null) target.restore(known) else timeline = Timeline()
                    }
                    loading = false
                }
            }
        }
    }

    fun more() {
        val cursor = timeline.cursor ?: return
        if (paging || loading || daemon == null) return
        paging = true
        val target = timeline
        act {
            try {
                val result =
                    client()
                        .rpc(
                            "fetch_agent_timeline_request",
                            json(
                                "agentId" to agentId,
                                "direction" to "before",
                                "cursor" to cursor,
                                "limit" to 60,
                                "projection" to "projected",
                            ),
                        )
                if (target === timeline) {
                    if (target.prepend(result)) publish(true) else watch(agentId, true)
                }
            } finally {
                if (target === timeline) paging = false
            }
        }
    }

    fun send(
        text: String,
        images: JSONArray,
        attachments: JSONArray,
        behavior: String,
        staged: Json? = null,
        success: () -> Unit,
    ) {
        val id = agentId
        val conversation = openedKey
        val c = daemon ?: return
        if (sending || id.isBlank() || loading) return
        sending = true
        act {
            try {
                val fields =
                    json(
                        "agentId" to id,
                        "messageId" to "msg_" + uuid().replace("-", ""),
                        "text" to text,
                        "attachments" to attachments.takeIf { it.length() > 0 },
                        "images" to images.takeIf { it.length() > 0 },
                    )
                val type = composerRequest(fields, info.obj("features"), behavior, staged)
                val p = try {
                    c.rpc(type, fields, 90000)
                } catch (e: Exception) {
                    // A turn can fail to start after the host has committed the switch.
                    if (staged != null && daemon === c && e !is CancellationException) reloadAgent(id)
                    throw e
                }
                if (daemon !== c) return@act
                check(p.str("agentId") == id && p.opt("accepted") == true) { "主机未接收消息" }
                if (staged != null) {
                    val updated = p.optJSONObject("agent")
                    if (p.str("deliveryStatus") != "queued") {
                        if (updated?.id == id) upsert(updated) else reloadAgent(id)
                    }
                }
                if (conversation != null && openedKey == conversation && attachments.length() > 0) {
                    sentDocuments.accept(fields.str("messageId"), attachments.objects())
                    scheduleSave()
                }
                success()
            } finally {
                sending = false
            }
        }
    }

    private val approving = mutableSetOf<AlertRoute>()

    fun permission(request: Json, response: Json) {
        if (daemon == null || request.id.isBlank() ||
            agent?.rows("pendingPermissions")?.none { it.id == request.id } != false
        ) return
        val d = daemon ?: return
        val id = agentId
        val route = AlertRoute(d.host.uid, workspaceId, id, false, request.id)
        if (!approving.add(route)) return
        act {
            try {
                val fresh = d.rpc("fetch_agent_request", json("agentId" to id)).obj("agent")
                if (d !== daemon || agentId != id || workspaceId != route.space ||
                    !route.matchesAgent(fresh)
                ) {
                    if (d === daemon) reloadAgent(id)
                    error("审批已失效，请重新查看")
                }
                d.send(
                    "agent_permission_response",
                    json("agentId" to id, "requestId" to request.id, "response" to response),
                )
                delay(400)
                if (d === daemon) reloadAgent(id)
            } finally {
                approving.remove(route)
            }
        }
    }

    fun agentAction(type: String, fields: Json = Json()) {
        if (daemon == null) return
        val id = agentId
        act {
            client().rpc(type, fields.put("agentId", id), 90000)
            if (type == "archive_agent_request") {
                removeAgent(id)
            } else reloadAgent(id)
        }
    }

    override fun onCleared() {
        notices.reset()
        tabs.flush()
        if (pendingDirectory != null) saveDirectory()
        if (pendingHistory != null) saveHistory()
        connectionJob?.cancel()
        session.cancel()
        wire?.close()
    }
}
