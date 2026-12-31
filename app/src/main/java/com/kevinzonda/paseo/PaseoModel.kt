package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.preference.AppearanceSettings
import com.kevinzonda.paseo.core.preference.ChatDisplay
import com.kevinzonda.paseo.core.protocol.fetchAgent
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.core.storage.ReadingSpot
import com.kevinzonda.paseo.core.storage.Storage
import com.kevinzonda.paseo.feature.chat.*
import com.kevinzonda.paseo.feature.composer.*
import com.kevinzonda.paseo.feature.files.ExplorerHistory
import com.kevinzonda.paseo.feature.files.FileDownload
import com.kevinzonda.paseo.feature.files.SavedDownload
import com.kevinzonda.paseo.feature.host.*
import com.kevinzonda.paseo.feature.media.RichResources
import com.kevinzonda.paseo.feature.notifications.NotificationController
import com.kevinzonda.paseo.feature.provider.ActiveProviderCatalog
import com.kevinzonda.paseo.feature.subagent.Subagents
import com.kevinzonda.paseo.feature.terminal.TerminalSlot
import com.kevinzonda.paseo.feature.terminal.handleTerminalExit
import com.kevinzonda.paseo.feature.tools.*
import com.kevinzonda.paseo.feature.workspace.WorkspaceTabs
import com.kevinzonda.paseo.feature.workspace.applyProjectUpdate
import com.kevinzonda.paseo.navigation.*
import java.io.IOException
import kotlinx.coroutines.*
import org.json.JSONArray

enum class Page {
    Home,
    Chat,
    NewChat,
    Hosts,
    Settings,
    Appearance,
    TabletLayout,
    About,
    Licenses,
    Document,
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
    get() = when (str("status")) {
        "running", "initializing", "starting" -> true
        else -> false
    }

internal data class AppNotice(
    val text: String,
    val file: SavedDownload? = null,
    val undoArchive: ArchiveUndo? = null,
)

class PaseoModel(app: Application) : AndroidViewModel(app) {
    internal var document by mutableStateOf(AboutDocument.Privacy)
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
    internal val pool = mutableStateMapOf<String, HostSession>()
    internal var selected by mutableStateOf<HostSession?>(null)
        private set
    internal val connections get() = pool.values.sortedWith(
        compareByDescending<HostSession> { it === selected }.thenBy { it.host.name }.thenBy { it.host.uid }
    )
    internal val activeSession get() = selected
    val active get() = selected?.host
    val daemon get() = selected?.daemon
    val status get() = ui(selected?.status ?: "未连接")
    val info get() = selected?.info ?: Json()
    val agents get() = selected?.agents.orEmpty()
    internal val agentsById get() = selected?.agentsById.orEmpty()
    val spaces get() = selected?.spaces.orEmpty()
    internal var accessRevision by mutableIntStateOf(0)
        private set
    var reports by mutableStateOf(listOf<Json>())
    var providers by mutableStateOf(listOf<Json>())
    var forkContext by mutableStateOf<Json?>(null)
    var insertText by mutableStateOf("")
    internal val tabs = WorkspaceTabs(this)
    internal val workspaceExpansion = WorkspaceExpansion(this)
    internal val tabletLaunch = TabletLaunch()

    private val conversation = ConversationController(this)
    private val sender = MessageSender(this)
    internal val currentRoute get() = Conversation(active?.uid.orEmpty(), workspaceId, agentId)
    internal val pendingTurns = mutableStateMapOf<Conversation, PendingTurn>()
    internal val pendingTurn get() = pendingTurns[currentRoute]
    internal val uploads = mutableStateMapOf<Conversation, Outgoing>()
    internal var queueUploading by mutableStateOf(false)
    val uploading get() = queueUploading || currentRoute in uploads
    val sending get() = sender.sending(currentRoute)
    internal val navigationBlocked get() = queueUploading || sender.blocksNavigation
    internal val submittingAnywhere get() =
        queueUploading || uploads.isNotEmpty() || sender.active || tabs.creatingDrafts
    internal fun deliveryPhase(key: Conversation) = conversation.deliveryPhase(key)
    internal fun queueDraft(key: Conversation) = conversation.queueDraft(key)
    internal fun hasPendingFiles(agent: String) = conversation.hasPendingFiles(agent)
    internal fun filesFor(key: String) = conversation.filesFor(key)

    internal fun hasFiles(key: String) = conversation.hasFiles(key)
    internal fun discardFiles(key: String) = conversation.discardFiles(key)
    internal fun archiveWarning(ids: Set<String>) = conversation.archiveWarning(ids)
    internal fun withdrawingFrom(ids: Set<String>) = conversation.withdrawingFrom(ids)
    internal val approvalActions: ApprovalActions get() = conversation
    internal fun isStopping(route: Conversation) = conversation.isStopping(route)
    internal fun stopTask(route: Conversation) = conversation.stopTask(route)
    internal fun renameChat(title: String) = conversation.rename(title)
    internal fun archiveChat() = conversation.archive()
    internal fun refreshChat() = conversation.refresh()
    internal fun rewindChat(messageId: String) = conversation.rewind(messageId)

    internal fun send(
        text: String,
        images: JSONArray,
        attachments: JSONArray,
        behavior: String,
        staged: Json? = null,
        messageKey: String = "msg_" + uuid().replace("-", ""),
        target: Conversation? = null,
        failed: () -> Boolean = { true },
        success: (SendReceipt) -> Unit,
    ) = sender.send(text, images, attachments, behavior, staged, messageKey, target, failed, success)

    internal val sentDocuments get() = queueDraft(currentRoute).sentDocuments
    var chatPosition = 0 to 0
    var jumpTo by mutableStateOf("")
    internal var jumpMatch: IntRange? = null
    var agentId by mutableStateOf("")
    var workspaceId by mutableStateOf("")
    val agent by derivedStateOf(structuralEqualityPolicy()) { agentsById[agentId] }
    val space by derivedStateOf(structuralEqualityPolicy()) { selected?.workspacesById?.get(workspaceId) }

    private val navigation = NavigationController(this)
    val page get() = navigation.page
    val previous get() = navigation.previous
    internal val navigationPages get() = navigation.navigationPages

    internal fun mountChat() = navigation.mountChat()
    internal fun unmountChat() = navigation.unmountChat()
    fun navigate(to: Page) = navigation.navigate(to)
    internal fun openCommands(query: String) = navigation.navigate(Page.CommandCenter, query)
    internal val commandQuery get() = navigation.commandQuery
    internal fun enterWorkspacePage(to: Page) = navigation.enterWorkspacePage(to)
    fun back() = navigation.back()
    fun home() = navigation.home()
    val subagents = Subagents()
    internal val explorer = ExplorerHistory()
    internal val queueEvents = LiveQueueEvents()
    private val appearance = AppearanceSettings(prefs)
    var darkTone by appearance::darkTone
    var theme by appearance::theme
    var glass by appearance::glass
    var font by appearance::font
    internal var sendBehavior by appearance::sendBehavior
    var showVoiceInput by appearance::showVoiceInput
    internal var sidebarProviderIcons by appearance::sidebarProviderIcons
    var motion by appearance::motion
    internal var activityFrameRate by appearance::activityFrameRate
    var streamFadeMs by appearance::streamFadeMs
    var autoPreviewImages by appearance::autoPreviewImages
    var notify by appearance::notify
    val chatDisplay get() = appearance.chatDisplay
    fun setChatDisplay(mode: ChatDisplay) = appearance.setChatDisplay(mode)
    internal var terminalSink: TerminalSlot? = null
    private var session = SupervisorJob()
    internal val scope
        get() = CoroutineScope(session + Dispatchers.Main.immediate)

    internal val cache = CacheCoordinator(this, app)
    private val stream = TimelineController(this, cache)
    val entries get() = stream.entries
    val older get() = stream.older
    val loading get() = stream.loading
    val paging get() = stream.paging
    internal val pagingFailed get() = stream.pagingFailed
    internal val timelineEpoch get() = stream.timelineEpoch
    internal val timelineRevision get() = stream.timelineRevision
    internal val timelineBefore get() = stream.timelineBefore
    val messageTime get() = stream.messageTime
    internal var restoreSpot by stream::restoreSpot
    internal val openedKey get() = stream.openedKey
    internal fun scheduleSave() = stream.scheduleSave()
    internal fun readingSpot(id: String) = stream.readingSpot(id)
    internal fun savePosition(id: String, spot: ReadingSpot?) = stream.savePosition(id, spot)
    internal fun releaseTimeline() = stream.release()
    fun watch(id: String, fresh: Boolean = false) = stream.watch(id, fresh)
    fun more(inlineErrors: Boolean = false) = stream.more(inlineErrors)

    internal fun saveDirectory(owner: HostSession? = selected) = cache.saveDirectory(owner)
    internal suspend fun restoreDirectory(owner: HostSession) = cache.restoreDirectory(owner)
    val cachedIds get() = selected?.cachedIds.orEmpty()
    val directoryTime get() = selected?.directoryTime ?: 0L
    val cacheError get() = selected?.cacheError == true

    fun clearCache() {
        val uid = active?.uid ?: return
        // Offline history is disposable. Workspace tabs include unsent drafts.
        tabs.flush()
        subagents.clear()
        val owner = selected ?: return
        owner.cacheGeneration++
        owner.pendingDirectory?.cancel()
        owner.pendingDirectory = null
        stream.resetCache()
        owner.cachedIds = emptySet()
        owner.cacheError = false
        owner.directoryTime = 0
        if (daemon == null) {
            home()
            owner.agents = emptyList()
            owner.spaces = emptyList()
            workspaceId = ""
        }
        cache.purge(uid)
    }

    internal fun removeAgent(id: String, owner: HostSession? = selected) {
        if (owner == null) return
        cache.recentChats.forget(owner.host.uid) { it.agent == id }
        notices.resolved(owner.host.uid, id, "")
        conversation.forgetAgent(owner.host.uid, id)
        owner.agents = owner.agents.filterNot { it.id == id }
        if (selected === owner) {
            tabs.removeAgent(id)
            if (agentId == id) home()
        }
        if (!owner.refreshing) saveDirectory(owner)
    }

    private val directory = DirectorySync(this)
    private val manager = HostConnectionManager(this)
    private var foregroundStatus: Job? = null
    private var stopped = false

    internal fun onBackground() {
        cache.setBackground(true)
        stopped = true
        manager.onBackground()
        stream.onBackground()
        foregroundStatus?.cancel()
    }

    internal fun onForeground() {
        cache.setBackground(false)
        // Initial startup connects saved hosts. Keep this flag across Activity recreation.
        if (!stopped) return
        stopped = false
        manager.onForeground()
        stream.onForeground()
        // Reconnect already restores the directory and timeline. On a surviving
        // socket refresh just the visible chat without blocking live events.
        val c = daemon ?: return
        if (page != Page.Chat) return
        val previous = agent ?: return
        if (selected?.refreshing != false) return
        foregroundStatus?.cancel()
        foregroundStatus = scope.launch {
            val updated = try {
                c.fetchAgent(previous.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch // A background refresh should not surface a chat error.
            }
            // A pushed status, chat switch or directory replacement wins the race.
            if (daemon === c && agent === previous && selected?.refreshing == false &&
                updated.id == previous.id && updated.str("workspaceId") == workspaceId
            ) upsert(updated)
        }
    }

    internal fun connect(initial: Host, explicit: Boolean = false) = manager.connect(initial, explicit)
    fun retry() = manager.retry()
    suspend fun refresh(c: Daemon = client(), subscribe: Boolean = false) = directory.refresh(c, subscribe)
    internal suspend fun fetchPages(c: Daemon, work: Boolean, subscribe: Boolean, info: Json) =
        directory.fetchPages(c, work, subscribe, info)

    internal fun reconcileDirectory(owner: HostSession) {
        cache.recentChats.forget(owner.host.uid) { owner.findAgent(it.workspace, it.agent) == null }
        if (selected === owner) tabs.reconcile(true)
    }

    internal fun onWireRetired() {
        pendingTurns.clear()
        stream.disconnected()
        reports = emptyList()
        terminalSink = null
    }

    internal val notices = NotificationController(this)

    init {
        manager.observeNetwork()
        notices.observe(viewModelScope)
        val started = startupHosts(hosts, prefs.getString("host", null), prefs.getStringSet("online-hosts", null))
        started.forEach { manager.start(it) }
        started.firstOrNull()?.let { select(pool.getValue(it.uid)) }
    }

    internal fun clearSelection() {
        navigation.keepChat()
        subagents.clear()
        stream.clear()
        chatPosition = 0 to 0
        jumpTo = ""
        jumpMatch = null
        insertText = ""
        agentId = ""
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
    internal fun detach() {
        rich.closeViewer()
        rich.link = null
        rich.refused = false
        notices.leaveHost()
        session.cancel()
        session = SupervisorJob()
        stream.detach()
        terminalSink = null
        sender.detach()
        pendingTurns.clear()
        uploads.clear()
        queueUploading = false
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
        navigation.reset()
    }

    internal fun rememberHosts() {
        val saved = hosts.mapTo(mutableSetOf()) { it.uid }
        val ids = pool.keys.intersect(saved)
        val current = active?.uid?.takeIf { it in ids } ?: ids.firstOrNull()
        prefs.edit().putString("host", current).putStringSet("online-hosts", ids).apply()
    }

    internal fun select(owner: HostSession) {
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

    internal fun canSwitch(sameHostNavigation: Boolean = false): Boolean {
        val blocked = if (sameHostNavigation) navigationBlocked else submittingAnywhere
        if (!blocked && !tabs.creatingTerminal) return true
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
        if (!canSwitch(sameHostNavigation = owner === selected)) return false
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
        cache.recentChats.forget(owner.host.uid)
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
        conversation.forgetHost(host.uid)
        forgetNavigationHost(this@PaseoModel, host.uid)
        explorer.forget(host.uid)
        hosts = hosts.filterNot { it.uid == host.uid }
        storage.store(hosts)
        cache.purge(host.uid)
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
            if (selected === owner) connect(updated) else manager.start(updated)
        }
    }

    private val activeCatalog = ActiveProviderCatalog()
    fun loadProviders(cwd: String? = null, force: Boolean = false) = activeCatalog.load(this, cwd, force)

    internal fun refreshNotificationAgent(a: Json) = upsert(a)

    internal fun upsert(a: Json, owner: HostSession? = selected) {
        if (a.id.isBlank() || owner == null) return
        if (a.str("archivedAt").isNotBlank()) {
            removeAgent(a.id, owner)
            return
        }
        cache.directoryChanged(owner)
        cache.recentChats.forget(owner.host.uid) { it.agent == a.id && it.workspace != a.str("workspaceId") }
        owner.upsert(a)
    }

    fun reloadAgent(id: String) = act {
        val c = client()
        val result = c.fetchAgent(id)
        if (c === daemon) upsert(result)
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

    internal fun onEvent(owner: HostSession, type: String, p: Json) {
        if (owner.refreshing && (type == "agent_update" || type == "agent_deleted" ||
                type == "workspace_update" || type == "project.update")) {
            owner.directoryEvents.add(type to p)
            return
        }
        val id = p.str("agentId")
        val uid = owner.host.uid
        if (type == "agent_stream") Diagnostics.sendEvent(uid, p)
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
                cache.directoryChanged(owner)
            }
            "workspace_update" -> {
                cache.directoryChanged(owner)
                val w = p.obj("workspace")
                if (p.str("kind") == "remove") {
                    owner.removeWorkspace(p.id)
                    cache.recentChats.forget(uid) { it.workspace == p.id }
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
                    val result = c.fetchAgent(id)
                    if (owner.daemon === c) upsert(result, owner)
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
            else -> stream.onEvent(type, p, id)
        }
    }

    fun open(a: Json) = openChat(a, acknowledge = true)

    internal fun openChat(a: Json, acknowledge: Boolean) {
        if (active == null) return
        if (a.id.isBlank()) return
        navigation.keepChat()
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

    override fun onCleared() {
        notices.reset()
        tabs.flush()
        stream.flush()
        session.cancel()
        for (owner in connections) {
            if (owner.pendingDirectory != null) saveDirectory(owner)
            owner.stop()
        }
    }
}
