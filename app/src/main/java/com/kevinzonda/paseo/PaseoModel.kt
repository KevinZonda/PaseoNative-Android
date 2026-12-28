package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

enum class Page {
    Home,
    Chat,
    NewChat,
    Hosts,
    Settings,
    Diagnostics,
    Files,
    Git,
    Terminal,
    Schedules,
    Plugins,
    Commands,
    CommandCenter,
    Search,
    Archive,
    Usage,
    Scripts,
}

val Json.id
    get() = str("id")
val Json.title
    get() = str("title", str("name", str("provider", ui("未命名"))))
val Json.cwd
    get() = str("workspaceDirectory", str("cwd"))
val Json.busy
    get() = str("status") in listOf("running", "initializing", "starting")

internal data class AppNotice(
    val text: String,
    val file: SavedDownload? = null,
    val undoArchive: ArchiveUndo? = null,
)

class PaseoModel(app: Application) : AndroidViewModel(app) {
    internal val tabletWorkspace by lazy { TabletWorkspace(app) }
    val storage = Storage(app)
    internal var download by mutableStateOf<FileDownload?>(null)
    internal val rich = RichResources(app, storage)
    internal val pairing = PairingReview()
    val prefs = storage.prefs
    internal var notice by mutableStateOf(AppNotice(""))
    var error: String
        get() = notice.text
        set(value) { notice = AppNotice(value) }
    var hosts by
        mutableStateOf(
            runCatching { storage.hosts() }
                .onFailure { error = ui("无法打开已保存的主机") }
                .getOrDefault(emptyList())
        )
    private val pool = mutableStateMapOf<String, HostSession>()
    private var selected by mutableStateOf<HostSession?>(null)
    internal val connections get() = pool.values.sortedWith(
        compareByDescending<HostSession> { it === selected }.thenBy { it.host.name }.thenBy { it.host.uid }
    )
    internal val activeSession get() = selected
    val active get() = selected?.host
    val daemon get() = selected?.daemon
    val status get() = ui(selected?.status ?: "未连接")
    val info get() = selected?.info ?: Json()
    val agents get() = selected?.agents.orEmpty()
    val spaces get() = selected?.spaces.orEmpty()
    internal var accessRevision by mutableIntStateOf(0)
        private set
    var reports by mutableStateOf(listOf<Json>())
    var providers by mutableStateOf(listOf<Json>())
    var forkContext by mutableStateOf<Json?>(null)
    var insertText by mutableStateOf("")
    internal val tabs = WorkspaceTabs(this)
    internal val tabletLaunch = TabletLaunch()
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
    internal var jumpMatch: IntRange? = null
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
    internal var sendingMessageId by mutableStateOf<String?>(null)
        private set
    val sending get() = sendingMessageId != null
    var page by mutableStateOf(Page.Home)
    var previous by mutableStateOf(Page.Home)
    val subagents = Subagents()
    internal val explorer = ExplorerHistory()
    var darkTone by mutableIntStateOf(prefs.getInt("darkTone", 0))
    var theme by mutableIntStateOf(prefs.getInt("theme", 0))
    var glass by mutableIntStateOf(prefs.getInt("glass", 1))
    var font by mutableFloatStateOf(prefs.getFloat("font", 16f))
    internal val queueEvents = LiveQueueEvents()
    internal var sendBehavior by mutableStateOf(
        prefs.getString("sendBehavior", null)?.takeIf { it in sendModes } ?: "queue"
    )
    var showVoiceInput by mutableStateOf(prefs.getBoolean("showVoiceInput", true))
    var motion by mutableStateOf(prefs.getBoolean("motion", true))
    private val chatDisplayState = mutableStateOf(prefs.readChatDisplay())
    val chatDisplay by chatDisplayState

    fun setChatDisplay(mode: ChatDisplay) {
        chatDisplayState.value = mode
        prefs.saveChatDisplay(mode)
    }

    var streamFadeMs by mutableIntStateOf(
        prefs.getInt("streamFadeMs", DefaultStreamFadeMs).takeIf { it in streamFadeOptions } ?: DefaultStreamFadeMs
    )
    var autoPreviewImages by mutableStateOf(prefs.getBoolean("autoPreviewImages", false))
    var notify by mutableStateOf(prefs.getBoolean("notify", false))
    internal var terminalSink: TerminalSlot? = null
    private var session = SupervisorJob()
    private val scope
        get() = CoroutineScope(session + Dispatchers.Main.immediate)

    private var selection: Job? = null
    private var timeline = Timeline()
    internal var timelineEpoch by mutableStateOf("")
    internal var timelineRevision by mutableIntStateOf(0)
    internal val timelineBefore get() = timeline.cursor?.optLong("seq")
    private var subscription: String? = null
    private var publishJob: Job? = null
    private val history = mutableStateListOf<Page>()
    internal val navigationPages: List<Page>
        get() = pageStack(history, page)

    // A button/key pop may keep the outgoing chat on screen for the exit transition.
    // Only retire that selection after its last composition has actually left.
    private var chatWindows = 0
    private var leavingChat = false

    internal fun mountChat() { chatWindows++ }

    internal fun unmountChat() {
        chatWindows--
        if (chatWindows == 0 && leavingChat) {
            clearSelection()
            replaceSubscription("")
        }
    }

    private val cache =
        OfflineStore(java.io.File(app.noBackupFilesDir, "offline-v1"), storage.cipher)
    private val cacheWrites = CoroutineScope(SupervisorJob() + cacheIO)
    private val recentChats = RecentChats()
    private var pendingHistory: Job? = null
    private var openedKey: Conversation? = null
    val cachedIds get() = selected?.cachedIds.orEmpty()
    val directoryTime get() = selected?.directoryTime ?: 0L
    var messageTime by mutableLongStateOf(0L)
        private set

    val cacheError get() = selected?.cacheError == true

    internal var restoreSpot by mutableStateOf<ReadingSpot?>(null)
    private var lastSpot: ReadingSpot? = null

    // Reads, snapshots, eviction and removals are serialized across host switches. Never let
    // a callback from a previous connection repaint an unrelated directory.
    private fun writeCache(host: String, operation: () -> Set<String>?) {
        val owner = pool[host] ?: return
        val token = owner.cacheGeneration
        cacheWrites.launch {
            val outcome = runCatching { operation() }
            withContext(Dispatchers.Main.immediate) {
                if (owner.cacheGeneration != token || owner !== pool[host]) return@withContext
                outcome
                    .onSuccess { ids -> if (ids != null) owner.cachedIds = ids }
                    .onFailure { owner.cacheError = true }
            }
        }
    }

    private suspend fun restoreDirectory(owner: HostSession) {
        val uid = owner.host.uid
        val token = owner.cacheGeneration
        val result = runCatching {
            withContext(cacheIO) {
                val data = cache.loadDirectory(uid) ?: return@withContext null
                data to cache.cached(uid, data.agents)
            }
        }
        currentCoroutineContext().ensureActive()
        if (token != owner.cacheGeneration || pool[uid] !== owner || owner.daemon != null) return
        val (data, ids) = result.onFailure { owner.cacheError = true }.getOrNull() ?: return
        owner.spaces = data.work
        owner.agents = data.agents
        owner.cachedIds = ids
        owner.directoryTime = data.time
        if (owner === selected) {
            workspaceId = spaces.foregroundSpaces().firstOrNull()?.id.orEmpty()
            tabs.reconcile(false)
        }
    }

    private fun saveDirectory(owner: HostSession? = selected) {
        if (owner?.daemon == null) return
        val uid = owner.host.uid
        owner.pendingDirectory?.cancel()
        owner.pendingDirectory = null
        val data = Directory(owner.spaces, owner.agents)
        owner.directoryTime = data.time
        writeCache(uid) { cache.saveDirectory(uid, data) }
    }

    private fun directoryChanged(owner: HostSession) {
        if (owner.daemon == null || owner.pendingDirectory != null || owner.refreshing) return
        owner.pendingDirectory = viewModelScope.launch {
            delay(300)
            owner.pendingDirectory = null
            saveDirectory(owner)
        }
    }

    private fun saveHistory() {
        pendingHistory?.cancel()
        pendingHistory = null
        val key = openedKey ?: return
        val history = sentDocuments.cached(timeline.history() ?: return)
        if (active?.uid != key.host || agent?.id != key.agent || workspaceId != key.workspace) return
        messageTime = history.savedAt
        recentChats.save(key, history, lastSpot)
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

    internal fun readingSpot(id: String) = lastSpot.takeIf { openedKey?.agent == id }

    internal fun savePosition(id: String, spot: ReadingSpot?) {
        val key = openedKey ?: return
        if (key.agent != id || entries.isEmpty() || spot == lastSpot) return
        lastSpot = spot
        recentChats.position(key, spot)
        writeCache(key.host) {
            cache.saveSpot(key, spot)
            null
        }
    }

    private fun purge(uid: String) {
        recentChats.forget(uid)
        explorer.clearSnapshots(uid)
        rich.cache.invalidate()
        rich.missingImages.clear(uid)
        if (rich.link?.uid == uid) rich.link = null
        cacheWrites.launch {
            val filesCleared = runCatching { rich.cache.clear(uid) }.isSuccess
            val success = runCatching { cache.clear(uid) }.isSuccess && filesCleared
            withContext(Dispatchers.Main.immediate) {
                if (!success) error = ui("无法清除缓存，请检查设备存储")
            }
        }
    }

    fun clearCache() {
        val uid = active?.uid ?: return
        // Offline history is disposable. Workspace tabs include unsent drafts.
        tabs.flush()
        subagents.clear()
        val owner = selected ?: return
        owner.cacheGeneration++
        owner.pendingDirectory?.cancel()
        owner.pendingDirectory = null
        pendingHistory?.cancel()
        pendingHistory = null
        owner.cachedIds = emptySet()
        owner.cacheError = false
        owner.directoryTime = 0
        messageTime = 0
        if (daemon == null) {
            home()
            owner.agents = emptyList()
            owner.spaces = emptyList()
            workspaceId = ""
        }
        purge(uid)
    }

    internal fun removeAgent(id: String, owner: HostSession? = selected) {
        if (owner == null) return
        recentChats.forget(owner.host.uid) { it.agent == id }
        notices.resolved(owner.host.uid, id, "")
        filesByChat.remove(owner.host.uid to "agent/$id")
        queueDrafts.keys.removeAll { it.host == owner.host.uid && it.agent == id }
        owner.agents = owner.agents.filterNot { it.id == id }
        if (selected === owner) {
            tabs.removeAgent(id)
            if (agentId == id) home()
        }
        if (!owner.refreshing) saveDirectory(owner)
    }

    private companion object {
        val cacheIO = Dispatchers.IO.limitedParallelism(1)
    }

    internal val notices = NotificationController(this)

    init {
        notices.observe(viewModelScope)
        val started = startupHosts(hosts, prefs.getString("host", null), prefs.getStringSet("online-hosts", null))
        started.forEach { start(it) }
        started.firstOrNull()?.let { select(pool.getValue(it.uid)) }
    }

    fun navigate(to: Page) {
        if (
            daemon == null &&
                to !in listOf(Page.Home, Page.Chat, Page.NewChat, Page.Search, Page.CommandCenter, Page.Settings, Page.Diagnostics, Page.Hosts)
        ) {
            error = ui("请先连接主机")
            return
        }
        if (to == Page.NewChat) {
            if (!canSwitch()) {
                forkContext = null
                return
            }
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
            if (chatWindows == 0) home()
            else {
                leavingChat = true
                navigate(Page.Home)
            }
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
        leavingChat = false
        subagents.clear()
        // A stream delta can be waiting for the next 40 ms render batch.
        if (pendingHistory != null || publishJob?.isActive == true) saveHistory()
        openedKey = null
        messageTime = 0
        lastSpot = null
        restoreSpot = null
        selection?.cancel()
        publishJob?.cancel()
        chatPosition = 0 to 0
        jumpTo = ""
        jumpMatch = null
        sentDocuments.clear()
        uploading = false
        insertText = ""
        agentId = ""
        entries = emptyList()
        older = false
        loading = false
        paging = false
        timeline = Timeline()
        timelineEpoch = ""
    }

    fun report(e: Throwable) {
        if (e is TimeoutCancellationException) error = ui("请求超时")
        if (e !is CancellationException) error = e.message?.take(260) ?: ui("请求失败")
    }

    fun act(task: suspend () -> Unit): Job = scope.launch {
        try {
            task()
        } catch (e: Exception) {
            if (isActive) report(e)
        }
    }

    fun client() = daemon ?: throw IOException(ui("尚未连接到主机"))

    // A screen change only retires the foreground timeline and the jobs launched by that UI.
    private fun detach() {
        rich.link = null
        rich.refused = false
        notices.leaveHost()
        session.cancel()
        session = SupervisorJob()
        daemon?.release(subscription)
        subscription = null
        terminalSink = null
        sendingMessageId = null
        clearSelection()
        tabs.detach()
        workspaceId = ""
        reports = emptyList()
        providers = emptyList()
        forkContext = null
        error = ""
        selected?.let { old ->
            // An unsuccessful initial pairing has no saved host entry to disconnect from.
            if (hosts.none { it.uid == old.host.uid }) {
                pool.remove(old.host.uid)
                old.stop()
            }
        }
        selected = null
        history.clear()
        page = Page.Home
        previous = Page.Home
    }

    private fun rememberHosts() {
        val saved = hosts.mapTo(mutableSetOf()) { it.uid }
        val ids = pool.keys.intersect(saved)
        val current = active?.uid?.takeIf { it in ids } ?: ids.firstOrNull()
        prefs.edit().putString("host", current).putStringSet("online-hosts", ids).apply()
    }

    private fun select(owner: HostSession) {
        if (owner !== selected) {
            detach()
            selected = owner
            rich.refused = owner.status == "连接被拒绝"
            tabs.attach(owner.host.uid)
            workspaceId = spaces.foregroundSpaces().firstOrNull()?.id.orEmpty()
            tabs.reconcile(daemon != null)
            if (daemon != null) loadProviders()
        }
        rememberHosts()
    }

    private fun canSwitch(): Boolean {
        if (!sending && !uploading && !tabs.submitting && !tabs.creatingTerminal) return true
        error = ui("请等待当前操作完成")
        return false
    }

    internal fun activateHost(host: Host): Boolean {
        val owner = pool[host.uid]
        if (owner?.daemon == null || !canSwitch()) return false
        select(owner)
        return true
    }

    internal fun openOnHost(host: Host, workspaceId: String, agentId: String = ""): Boolean {
        val owner = pool[host.uid] ?: return false
        if (!canSwitch()) return false
        val agent = owner.findAgent(workspaceId, agentId)
        if (agentId.isNotBlank() && agent == null ||
            agentId.isBlank() && workspaceId.isNotBlank() && owner.spaces.none { it.id == workspaceId }
        ) {
            error = ui("工作区或会话已变更，请刷新")
            return false
        }
        select(owner)
        if (agent != null) open(agent)
        else {
            home()
            this.workspaceId = workspaceId
        }
        return true
    }

    fun disconnect(host: Host? = active) {
        val owner = pool[host?.uid ?: return] ?: return
        if (owner === selected) {
            if (!canSwitch()) return
            detach()
        }
        if (owner.pendingDirectory != null) saveDirectory(owner)
        pool.remove(owner.host.uid)
        recentChats.forget(owner.host.uid)
        tabs.forgetCommands(owner.host.uid)
        owner.stop()
        val next = connections.firstOrNull { it.daemon != null } ?: connections.firstOrNull()
        if (selected == null && next != null) select(next) else rememberHosts()
        if (pool.isEmpty()) notices.reset()
    }

    fun removeHost(host: Host) = viewModelScope.launch {
        if (host.uid == active?.uid && !canSwitch()) return@launch
        val saved = hosts.find { it.uid == host.uid } ?: return@launch
        notices.removeHost(host.uid)
        if (saved !in hosts || (host.uid == active?.uid && !canSwitch())) return@launch
        disconnect(host)
        filesByChat.keys.removeAll { it.first == host.uid }
        queueDrafts.keys.removeAll { it.host == host.uid }
        forgetNavigationHost(this@PaseoModel, host.uid)
        explorer.forget(host.uid)
        hosts = hosts.filterNot { it.uid == host.uid }
        storage.store(hosts)
        purge(host.uid)
        prefs.edit().remove("fold/" + host.uid).remove("project-folder/" + host.uid).apply()
        prefs.all.keys
            .filter { it.startsWith("draft/${host.uid}/") }
            .forEach { storage.save(it, "") }
    }

    internal fun removeRoute(host: Host, route: Endpoint) {
        if (!canSwitch()) return
        val current = hosts.find { it.uid == host.uid } ?: return
        if (route !in current.routes || current.alternatives.isEmpty()) return
        val updated = current.withoutRoute(route)
        val next = hosts.map { if (it.uid == updated.uid) updated else it }
        storage.store(next)
        hosts = next
        val owner = pool[host.uid] ?: return
        if (owner.daemon != null && owner.host.endpoint == updated.endpoint) {
            owner.host = updated
        } else {
            if (selected === owner) connect(updated) else start(updated)
        }
    }

    internal fun connect(initial: Host, explicit: Boolean = false): HostSession.PendingRoute? {
        if (!canSwitch()) return null
        val firstPairing = explicit && active == null && hosts.isEmpty() && page == Page.Hosts
        val current = pool[initial.uid]
        if (explicit && current != null && current.host != initial && current.daemon != null) {
            error = ui("正在连接") + " " + initial.endpoint.description
            return current.PendingRoute(start(initial, explicit = true, testingFor = current))
        }
        if (current != null && current.host != initial && current === selected) detach()
        val owner = start(initial, explicit = explicit)
        if (owner === selected) home() else select(owner)
        if (firstPairing) tabletLaunch.firstPairing()
        if (explicit && owner.daemon == null) error = ui("正在连接") + " " + initial.endpoint.description
        return null
    }

    fun retry() {
        val owner = selected ?: return
        if (owner.daemon == null && !owner.manualRetry) start(owner.host, force = true)
    }

    private fun start(
        host: Host, force: Boolean = false, explicit: Boolean = false, testingFor: HostSession? = null,
    ): HostSession {
        val old = pool[host.uid]
        if (!force && old != null && old.canReuseLoop(host, explicit)) return old
        val owner = testingFor?.testRoute(host) ?: run {
            if (old?.pendingDirectory != null) saveDirectory(old)
            old?.stop()
            (old?.takeIf { it.host == host } ?: HostSession(host)).also { pool[host.uid] = it }
        }
        if (force) {
            owner.manualRetry = true
            owner.status = "正在重连"
        }
        val hadSession = old != null
        var testing = testingFor
        var origin = selected.takeIf { testing != null }
        val originPage = page
        owner.loop = viewModelScope.launch {
            if (testing == null && owner.directoryTime == 0L && hosts.any { it.uid == host.uid })
                restoreDirectory(owner)
            var retry = 0
            // A newly entered path must succeed on its own before it can become a fallback.
            var previous = hosts.find { it.uid == host.uid && it != host }
            var attempts = owner.host.dialOrder(host.endpoint.takeIf { explicit }).iterator()
            while (isActive) {
                val route = attempts.next()
                val base = owner.host
                val target = if (base.endpoint == route) base else base.withRoute(route)
                lateinit var c: Daemon
                c = Daemon(
                    target,
                    { type, p -> launch {
                        if (owner.wire === c) {
                            if (pool[host.uid] === owner) onEvent(owner, type, p)
                            else if (type == "agent_update" || type == "agent_deleted" ||
                                type == "workspace_update" || type == "project.update")
                                owner.directoryEvents.add(type to p)
                        }
                    } },
                    { slot, data, opcode ->
                        launch { if (daemon === c) terminalSink?.invoke(slot, data, opcode) }
                    },
                )
                owner.wire = c
                var online = false
                try {
                    owner.status = if (owner.manualRetry || retry > 0) "正在重连" else "正在连接"
                    Diagnostics.record(if (route.relay) LogStep.Relay else LogStep.Direct)
                    val quickAttempt = !route.relay && attempts.hasNext() && previous == null
                    val hello = withContext(Dispatchers.IO) {
                        if (quickAttempt)
                            withTimeout(5000) { c.connect() }
                        else c.connect()
                    }
                    val saved = c.host
                    val live = testing
                    if (live != null) {
                        // Do not publish a trial socket or consume another invitation on a second dial.
                        c.subscribeSession()
                        owner.spaces = fetchPages(c, true, true, hello)
                        owner.agents = fetchPages(c, false, true, hello)
                        currentCoroutineContext().ensureActive()
                        if (selected !== origin || page != originPage || !canSwitch()) break
                        val original = checkNotNull(previous)
                        check(pool[host.uid] === live && live.acceptsCandidate(owner, original) && original in hosts)
                    }
                    if (hosts.none { it == saved }) {
                        val updated = listOf(saved) + hosts.filterNot { it.uid == saved.uid }
                        storage.store(updated)
                        hosts = updated
                    }
                    owner.host = saved
                    previous = null
                    owner.info = hello
                    if (live != null) {
                        live.releaseCandidate(owner)
                        testing = null
                        origin = null
                        if (live.pendingDirectory != null) saveDirectory(live)
                        owner.cachedIds = live.cachedIds
                        pool[host.uid] = owner
                        select(owner)
                        live.stop()
                        owner.directoryEvents.toList().forEach { (type, p) -> onEvent(owner, type, p) }
                        owner.directoryEvents.clear()
                        recentChats.forget(host.uid) { owner.findAgent(it.workspace, it.agent) == null }
                        tabs.reconcile(true)
                        error = ui("连接成功")
                    } else {
                        rememberHosts()
                        c.subscribeSession()
                        refresh(c, true)
                    }
                    owner.wasOnline = true
                    owner.daemon = c
                    owner.manualRetry = false
                    online = true
                    Diagnostics.record(LogStep.Connected)
                    if (TrackAccess(hello).live) launch { c.tracks.subscribe(c) }
                    saveDirectory(owner)
                    retry = 0
                    owner.status = "已连接"
                    if (selected === owner) {
                        rich.refused = false
                        if (agent != null) watch(agentId) else if (agentId.isNotEmpty()) home()
                        loadProviders()
                    }
                    coroutineScope {
                        launch { notices.subscribe(owner, c) }
                        throw c.closed.await()
                    }
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    Diagnostics.record(if (online) LogStep.Lost else LogStep.Failed, failure = e)
                    owner.status = if (e is Refused) "连接被拒绝" else "连接中断"
                    if (testing != null) {
                        if (selected === origin) error = if (e is Refused) e.message ?: ui("连接被拒绝")
                            else ui("新连接未保存，已保留原有配置")
                        break
                    }
                    val rollback = previous
                    if (rollback != null) {
                        // Discard the unsaved edit, including any ticket or password it carried.
                        owner.host = rollback
                        if (selected === owner) error = if (e is Refused) e.message ?: ui("连接被拒绝")
                            else ui("新连接未保存，已保留原有配置")
                        if (e is Refused && selected === owner) rich.refused = true
                        if (!hadSession || e is Refused) {
                            owner.manualRetry = false
                            break
                        }
                        previous = null
                        attempts = rollback.dialOrder().iterator()
                        continue
                    }
                    if (selected === owner && e is Refused) rich.refused = true
                    if (e is Refused || hosts.none { it.uid == host.uid }) {
                        owner.manualRetry = false
                        if (selected === owner)
                            error = if (e is TimeoutCancellationException) ui("连接超时") else e.message ?: ui("无法连接")
                        else if (hosts.none { it.uid == host.uid }) pool.remove(host.uid)
                        break
                    }
                } finally {
                    testing?.releaseCandidate(owner)
                    c.close()
                    if (owner.wire === c) {
                        if (owner.pendingDirectory != null) saveDirectory(owner)
                        if (selected === owner) {
                            if (pendingHistory != null) saveHistory()
                            subscription = null
                            reports = emptyList()
                            terminalSink = null
                        }
                        if (online) owner.disconnectedAt = connectionClock()
                        owner.daemon = null
                        owner.wire = null
                        owner.refreshing = false
                        owner.directoryEvents.clear()
                    }
                }
                if (online) {
                    attempts = owner.host.dialOrder().filterNot { it.url == route.url }.iterator()
                }
                if (!attempts.hasNext()) {
                    owner.manualRetry = false
                    retry++
                    delay((1000L shl retry.coerceAtMost(4)))
                    attempts = owner.host.dialOrder().iterator()
                }
            }
        }
        return owner
    }

    suspend fun refresh(c: Daemon = client(), subscribe: Boolean = false) {
        val owner = pool[c.host.uid]?.takeIf { it.wire === c } ?: return
        val serial = ++owner.refreshSerial
        owner.refreshing = true
        try {
            val work = fetchPages(c, true, subscribe, owner.info)
            val list = fetchPages(c, false, subscribe, owner.info)
            if (c !== owner.wire || serial != owner.refreshSerial) return
            owner.spaces = work
            owner.agents = list
            recentChats.forget(owner.host.uid) { owner.findAgent(it.workspace, it.agent) == null }
            if (selected === owner) tabs.reconcile(true)
        } finally {
            if (c === owner.wire && serial == owner.refreshSerial) {
                owner.refreshing = false
                val pending = owner.directoryEvents.toList()
                owner.directoryEvents.clear()
                pending.forEach { (type, p) -> onEvent(owner, type, p) }
                if (selected === owner) reconcileSelection(c)
                if (owner.daemon === c) saveDirectory(owner)
            }
        }
    }

    private fun reconcileSelection(c: Daemon) {
        if (agentId.isNotBlank()) {
            val current = agent
            if (current == null) home()
            else if (workspaceId != current.str("workspaceId")) {
                workspaceId = current.str("workspaceId")
                tabs.agent(current)
                if (daemon === c) watch(agentId)
            }
        } else if (space == null && page != Page.NewChat && page != Page.Terminal)
            workspaceId = spaces.foregroundSpaces().firstOrNull()?.id.orEmpty()
    }

    private suspend fun fetchPages(c: Daemon, work: Boolean, subscribe: Boolean, info: Json): List<Json> {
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
            params.applyDirectoryScope(work, info)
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

    private val activeCatalog = ActiveProviderCatalog()
    fun loadProviders(cwd: String? = null, force: Boolean = false) = activeCatalog.load(this, cwd, force)

    internal fun refreshNotificationAgent(a: Json) = upsert(a)

    private fun upsert(a: Json, owner: HostSession? = selected) {
        if (a.id.isBlank() || owner == null) return
        if (a.str("archivedAt").isNotBlank()) {
            removeAgent(a.id, owner)
            return
        }
        directoryChanged(owner)
        recentChats.forget(owner.host.uid) { it.agent == a.id && it.workspace != a.str("workspaceId") }
        owner.upsert(a)
    }

    fun reloadAgent(id: String) = act {
        val c = client()
        val result = c.rpc("fetch_agent_request", json("agentId" to id))
        if (c === daemon) upsert(result.obj("agent"))
    }

    internal fun hostAction(owner: HostSession, task: suspend (Daemon) -> Unit) {
        val c = owner.daemon ?: return
        viewModelScope.launch {
            try {
                task(c)
            } catch (e: Exception) {
                if (owner.daemon === c && selected === owner) report(e)
            }
        }
    }

    private fun onEvent(owner: HostSession, type: String, p: Json) {
        if (owner.refreshing && (type == "agent_update" || type == "agent_deleted" ||
                type == "workspace_update" || type == "project.update")) {
            owner.directoryEvents.add(type to p)
            return
        }
        val id = p.str("agentId")
        val uid = owner.host.uid
        when (type) {
            "agent.queue.update" -> owner.daemon?.let { queueEvents.accept(it, p) }
            "agent_deleted" -> if (id.isNotBlank()) removeAgent(id, owner)
            "agent.archive.update", "workspace.archive.update" -> owner.daemon?.archiveEvents?.accept(type, p)
            "agent.background_work.update", "heartbeat.live.update" -> owner.daemon?.tracks?.accept(type, p)
            "status" -> if (p.str("status") == "server_info" &&
                p.str("serverId").isNotBlank() && p.str("serverId") == owner.info.str("serverId")
            ) {
                owner.info = p
                val current = owner.host
                val updated = current.withServerInfo(p)
                if (updated != current && current in hosts) {
                    val next = hosts.map { if (it == current) updated else it }
                    if (runCatching { storage.store(next) }.isSuccess) {
                        hosts = next
                        owner.host = updated
                    }
                }
            }
            "access.accounts.changed" -> if (selected === owner) accessRevision++
            "agent_update" ->
                if (p.str("kind") == "remove") removeAgent(id, owner)
                else upsert(p.obj("agent"), owner)
            "project.update" -> {
                owner.wire?.projects?.changed(p)
                owner.spaces = applyProjectUpdate(owner.spaces, p)
                directoryChanged(owner)
            }
            "workspace_update" -> {
                directoryChanged(owner)
                val w = p.obj("workspace")
                if (p.str("kind") == "remove") {
                    owner.removeWorkspace(p.id)
                    recentChats.forget(uid) { it.workspace == p.id }
                    notices.removeWorkspace(uid, p.id)
                    if (selected === owner && workspaceId == p.id) home()
                    saveDirectory(owner)
                } else if (w.id.isNotBlank())
                    owner.spaces = listOf(w) + owner.spaces.filterNot { it.id == w.id }
            }
            "agent_permission_request", "agent_permission_resolved" -> {
                if (type == "agent_permission_resolved")
                    notices.resolved(uid, id, p.str("requestId"))
                hostAction(owner) { c ->
                    val result = c.rpc("fetch_agent_request", json("agentId" to id))
                    if (owner.daemon === c) upsert(result.obj("agent"), owner)
                }
            }
            "agent_attention_required", "terminal_attention_required" -> notices.event(owner, type, p)
            else -> if (selected === owner) onSelectedEvent(type, p, id)
        }
    }

    private fun onSelectedEvent(type: String, p: Json, id: String) {
        when (type) {
            "terminal_stream_exit" -> handleTerminalExit(p, terminalSink, tabs::exited)
            "agent.provider_subagents.update" -> subagents.accept(p)
            "checkout_diff_update" -> explorer.feed?.accept(p)
            "usage.list_reports.update" -> {
                val report = p.obj("report")
                reports = reports.filterNot { it.id == report.id } + report
            }
            "providers_snapshot_update" -> activeCatalog.update(this, p)
            "agent.timeline.replacement" -> if (id == agentId && daemon != null) watch(id, true)
            "agent.timeline.rewind" -> if (id == agentId && daemon != null) {
                if (!timeline.rewind(p)) watch(id, true)
                else {
                    timelineRevision++
                    if (!loading) publish(true)
                }
            }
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
        timelineEpoch = timeline.currentEpoch
        entries = timeline.snapshot()
        older = timeline.cursor != null
        if (immediate) saveHistory() else scheduleSave()
    }

    fun open(a: Json) = openChat(a, acknowledge = true)

    internal fun openChat(a: Json, acknowledge: Boolean) {
        if (active == null) return
        if (a.id.isBlank()) return
        leavingChat = false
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
        if (acknowledge && a.optBoolean("requiresAttention"))
            act {
                client()
                    .send("clear_agent_attention", json("agentId" to a.id, "requestId" to uuid()))
            }
        loadProviders(a.cwd)
    }

    private fun replaceSubscription(id: String) = act { subscribe(id) }

    private suspend fun subscribe(id: String) {
        val c = daemon ?: return
        c.timelineLock.withLock {
            if (daemon !== c || agentId != id) return@withLock
            val old = subscription
            val ids = JSONArray()
            if (id.isNotEmpty()) ids.put(id)
            val response = withContext(NonCancellable) {
                c.rpc("agent.timeline.set_subscription.request", json("agentIds" to ids))
            }
            val created = response.str("subscriptionId")
            if (c !== daemon || !currentCoroutineContext().isActive) {
                c.release(created)
                return@withLock
            }
            subscription = created
            if (old != created) c.release(old)
        }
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
            sentDocuments.clear()
            restoreSpot = null
            lastSpot = null
            timelineEpoch = ""
            entries = emptyList()
            messageTime = 0
            older = false
        }
        if (pendingHistory != null) saveHistory()
        val prior = if (first) null else timeline.history()
        val warm = if (prior == null) recentChats[key] else null
        openedKey = key
        selection?.cancel()
        publishJob?.cancel()
        val target = Timeline()
        timeline = target
        loading = true
        paging = false
        val token = selected?.cacheGeneration
        val c = daemon
        // Paint the correct conversation before queuing any disk or network work. Keep
        // the live Timeline empty until catch-up has merged events racing the subscription.
        fun show(history: History, spot: ReadingSpot?) {
            sentDocuments.restore(history)
            timelineEpoch = history.epoch
            entries = history.entries
            messageTime = history.savedAt
            older = history.older != null
            if (first) {
                restoreSpot = spot
                lastSpot = spot
            }
        }
        if (warm != null) show(warm.history, warm.spot)
        selection = act {
            var saved = prior ?: warm?.history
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
                    if (token == selected?.cacheGeneration) {
                        val pair = read.onFailure { selected?.cacheError = true }.getOrNull()
                        saved = pair?.first
                        if (saved != null) {
                            show(saved, pair?.second)
                            recentChats.save(key, saved, lastSpot)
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

    internal fun send(
        text: String,
        images: JSONArray,
        attachments: JSONArray,
        behavior: String,
        staged: Json? = null,
        messageKey: String = "msg_" + uuid().replace("-", ""),
        failed: () -> Unit = {},
        success: (SendReceipt) -> Unit,
    ) {
        val id = agentId
        val conversation = openedKey
        val c = daemon ?: return
        if (sending || id.isBlank() || loading) return
        sendingMessageId = messageKey
        act {
            val started = System.nanoTime()
            var acknowledged = false
            try {
                val fields =
                    json(
                        "agentId" to id,
                        "messageId" to messageKey,
                        "text" to text,
                        "attachments" to attachments.takeIf { it.length() > 0 },
                        "images" to images.takeIf { it.length() > 0 },
                    )
                val type = composerRequest(fields, info.obj("features"), behavior, staged)
                Diagnostics.record(LogStep.Request)
                val p = try {
                    c.rpc(type, fields, 90000)
                } catch (e: Exception) {
                    // A turn can fail to start after the host has committed the switch.
                    if (staged != null && daemon === c && e !is CancellationException) reloadAgent(id)
                    throw e
                }
                if (daemon !== c) return@act
                val receipt = sendReceipt(p, id, messageKey)
                acknowledged = true
                Diagnostics.record(when {
                    receipt.queued -> LogStep.Queued
                    receipt.disposition == "steered" -> LogStep.Steered
                    receipt.disposition == "turn_started" -> LogStep.TurnStarted
                    else -> LogStep.Accepted
                }, elapsed = (System.nanoTime() - started) / 1_000_000)
                if (receipt.queued || behavior == "queue") queueEvents.refresh(c, id)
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
                success(receipt)
                Diagnostics.record(LogStep.Applied)
            } catch (e: Exception) {
                Diagnostics.record(if (acknowledged) LogStep.ApplyFailed else LogStep.Rejected, failure = e)
                if (e !is CancellationException) failed()
                throw e
            } finally {
                if (sendingMessageId == messageKey) sendingMessageId = null
            }
        }
    }

    internal fun archiveWarning(ids: Set<String>) = archiveWarning(active?.uid.orEmpty(), ids, queueDrafts)

    internal fun withdrawingFrom(ids: Set<String>) = queueDrafts.any { (key, draft) ->
        key.host == active?.uid && key.agent in ids && draft.withdrawing
    }

    private val approving = ApprovalSubmissions()

    internal fun pendingApproval(request: Json): String? =
        approving[AlertRoute(active?.uid.orEmpty(), workspaceId, agentId, false, request.id)]

    fun permission(request: Json, response: Json) {
        if (daemon == null || request.id.isBlank() ||
            agent?.rows("pendingPermissions")?.none { it.id == request.id } != false
        ) return
        val d = daemon ?: return
        val id = agentId
        val route = AlertRoute(d.host.uid, workspaceId, id, false, request.id)
        act {
            approving.submit(route, request.approvalLabel(response)) {
                val fresh = d.rpc("fetch_agent_request", json("agentId" to id)).obj("agent")
                if (d !== daemon || agentId != id || workspaceId != route.space ||
                    !route.matchesAgent(fresh)
                ) {
                    if (d === daemon) reloadAgent(id)
                    error(ui("审批已失效，请重新查看"))
                }
                d.send(
                    "agent_permission_response",
                    json("agentId" to id, "requestId" to request.id, "response" to response),
                )
                // send() only enqueues the response. Keep the decision locked while the
                // resolution event or a fresh agent snapshot confirms it was processed.
                for (wait in listOf(400L, 1000L, 2000L, 4000L, 8000L, 12000L)) {
                    delay(wait)
                    if (d !== daemon || agents.none { route.matchesAgent(it) }) return@submit
                    val updated = d.rpc("fetch_agent_request", json("agentId" to id)).obj("agent")
                    if (d !== daemon || agents.none { route.matchesAgent(it) }) return@submit
                    if (updated.id == id && !route.matchesAgent(updated)) {
                        upsert(updated)
                        return@submit
                    }
                }
                error(ui("主机尚未确认审批，请核对状态后重试"))
            }
        }
    }

    // A screen change must not cancel an in-flight stop or enable a second request.
    private val stopping = mutableStateMapOf<Conversation, Daemon>()

    internal fun isStopping(route: Conversation) = stopping[route]?.let { it === daemon } == true

    internal fun stopTask(route: Conversation) {
        val owner = selected ?: return
        if (route.host != owner.host.uid || route.workspace != workspaceId ||
            route.agent != agentId || agent?.busy != true) return
        hostAction(owner) { client ->
            if (stopping[route] === client) return@hostAction
            stopping[route] = client
            try {
                val fields = json("agentId" to route.agent)
                val reply = client.rpc("cancel_agent_request", fields, 90000)
                if (owner.daemon !== client) return@hostAction
                val updated = reply.obj("agent").takeIf { it.id == route.agent && !it.busy }
                    ?: client.rpc("fetch_agent_request", json("agentId" to route.agent)).obj("agent")
                if (owner.daemon === client && updated.id == route.agent) upsert(updated, owner)
            } finally {
                if (stopping[route] === client) stopping.remove(route)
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
        if (pendingHistory != null) saveHistory()
        session.cancel()
        for (owner in connections) {
            if (owner.pendingDirectory != null) saveDirectory(owner)
            owner.stop()
        }
    }
}
