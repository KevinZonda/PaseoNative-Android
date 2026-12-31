package com.kevinzonda.paseo.feature.files

import androidx.compose.runtime.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.feature.git.GitDrafts
import com.kevinzonda.paseo.feature.git.ReviewDraft
import com.kevinzonda.paseo.feature.git.ReviewKey
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class WorkspaceKey(val host: String, val workspace: String, val cwd: String)

internal enum class ExplorerTab {
    Files,
    Changes,
}

internal enum class ExplorerSort(private val source: String) {
    Name("名称"),
    Modified("时间"),
    Size("大小");

    val label get() = ui(source)
}

internal data class PanelPosition(val index: Int = 0, val offset: Int = 0)

/** Only UI preferences survive a panel close. Never retain file contents or a diff here. */
internal class ExplorerPosition {
    // The right pane can temporarily show a task instead of the workspace. Keep only
    // the path in the bounded workspace history, independent of file bytes and drafts.
    val tabletPreview = mutableStateOf<String?>(null)
    val documents = DocumentPreviews()
    private var currentTab by mutableStateOf(ExplorerTab.Files)
    var tab: ExplorerTab
        get() = currentTab
        set(value) {
            // The chat's changes shortcut explicitly targets the diff, not the last file.
            if (value == ExplorerTab.Changes) tabletPreview.value = null
            currentTab = value
        }
    var expanded by mutableStateOf(emptySet<String>())
    var selected by mutableStateOf(".")
    var hidden by mutableStateOf(false)
    var sort by mutableStateOf(ExplorerSort.Name)
    var descending by mutableStateOf(false)
    var treeScroll = PanelPosition()
    var changesScroll = PanelPosition()
    var openChanges by mutableStateOf<Set<String>?>(null)

    fun toggle(path: String) {
        if (path in expanded) {
            expanded -= path
            selected = path.substringBeforeLast('/', ".")
        } else {
            expanded += path
            selected = path
        }
    }

    fun reveal(path: String) {
        val ancestors = generateSequence(path) { it.substringBeforeLast('/', "").ifEmpty { null } }
        expanded += ancestors.toSet()
        selected = path
    }
}

// Separate the short-lived in-memory snapshots from long-lived panel preferences.
// Never retain a socket, file bytes, or a subscription owner across connections.
internal class ExplorerSnapshot {
    val folders = mutableStateMapOf<String, FolderResult>()
    var changes by mutableStateOf(ExplorerChanges())
}

internal class ExplorerHistory {
    private val positions =
        object : LinkedHashMap<WorkspaceKey, ExplorerPosition>(16, .75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<WorkspaceKey, ExplorerPosition>?
            ) = size > 32
        }

    fun position(key: WorkspaceKey) = positions.getOrPut(key) { ExplorerPosition() }

    private val snapshots = LinkedHashMap<WorkspaceKey, ExplorerSnapshot>(4, .75f, true)

    fun snapshot(key: WorkspaceKey): ExplorerSnapshot {
        val value = snapshots.getOrPut(key) { ExplorerSnapshot() }
        if (snapshots.size > 3) snapshots.remove(snapshots.keys.first())
        return value
    }

    fun clearSnapshots(host: String) {
        snapshots.keys.removeAll { it.host == host }
    }

    fun forget(host: String) {
        clearSnapshots(host)
        positions.keys.removeAll { it.host == host }
        reviews.keys.removeAll { it.owner.host == host }
        gitDrafts.keys.removeAll { it.first.host == host }
        edits.keys.filter { it.first.host == host }.forEach { edits.remove(it) }
    }

    // Active edits live only in this model, independently of sockets, panels and Android state.
    val edits = mutableStateMapOf<Pair<WorkspaceKey, String>, FileDraft>()

    private val reviews = mutableMapOf<ReviewKey, ReviewDraft>()

    fun review(key: ReviewKey) = reviews.getOrPut(key) { ReviewDraft() }

    // A reconnect recreates GitDetails. Keep unsent text scoped to this checkout, not its socket.
    private val gitDrafts = mutableMapOf<Pair<WorkspaceKey, String>, GitDrafts>()

    fun gitDraft(owner: WorkspaceKey, branch: String) =
        gitDrafts.getOrPut(owner to branch) { GitDrafts() }

    // A Git operation can outlive the surface that started it.
    val gitWrites = mutableStateMapOf<WorkspaceKey, Boolean>()

    var feed: ExplorerChanges? = null
}

internal fun sortedEntries(
    entries: List<ExplorerEntry>,
    sort: ExplorerSort,
    descending: Boolean,
    showHidden: Boolean,
): List<ExplorerEntry> {
    val name =
        compareBy<ExplorerEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
            .thenBy { it.name }
    val order =
        when (sort) {
            ExplorerSort.Name -> name
            ExplorerSort.Modified -> compareBy<ExplorerEntry> { it.modified }.then(name)
            ExplorerSort.Size -> compareBy<ExplorerEntry> { it.size }.then(name)
        }
    val visible = entries.filterTo(ArrayList(entries.size)) { showHidden || !it.hidden }
    visible.sortWith(compareBy<ExplorerEntry> { !it.directory }.then(if (descending) order.reversed() else order))
    return visible
}

internal data class FolderResult(
    val entries: List<ExplorerEntry> = emptyList(),
    val error: String? = null,
) {
    val directories = entries.filter { it.directory }

    // The listing is immutable. Replacing or evicting it also drops the cached projection.
    // Expansion only changes which folders are visited, never the order inside a folder.
    private class Projection(
        val sort: ExplorerSort, val descending: Boolean, val hidden: Boolean, val depth: Int,
        val rows: List<TreeRow.Item>,
    )

    private var projection: Projection? = null

    fun rows(sort: ExplorerSort, descending: Boolean, hidden: Boolean, depth: Int): List<TreeRow.Item> {
        val cached = projection
        if (cached != null && cached.sort == sort && cached.descending == descending &&
            cached.hidden == hidden && cached.depth == depth) return cached.rows
        val rows = sortedEntries(entries, sort, descending, hidden).map { TreeRow.Item(it, depth) }
        projection = Projection(sort, descending, hidden, depth, rows)
        return rows
    }
}

internal class WorkspaceTree(
    private val client: Daemon?,
    private val cwd: String,
    private val snapshot: ExplorerSnapshot = ExplorerSnapshot(),
) {
    private val permits = Semaphore(4)
    private val folders = snapshot.folders
    // A new connection or manual refresh walks the current host, never cached children.
    // A refresh can return identical cached entries. Readiness must still recompose the toolbar.
    private val refreshed = mutableStateSetOf<String>()
    val ready get() = root != null

    val root
        get() = folders["."]

    fun canCreateAt(path: String) = path in refreshed && folders[path]?.let { it.error == null } == true

    fun cachedMatches(query: String): List<ExplorerEntry> =
        folders.values.asSequence().flatMap { it.entries.asSequence() }
            .filter { it.path.contains(query, ignoreCase = true) }
            .take(100).toList()

    suspend fun load(expanded: Set<String>, hidden: Boolean) {
        val client = client ?: return
        // Visit only expanded children still present on the host. A stale path from a
        // deleted folder or another workspace cannot initiate an arbitrary read.
        suspend fun visit(path: String) {
            val result =
                folders[path]?.takeIf { path in refreshed }
                    ?: permits.withPermit {
                        val folder =
                            try {
                                FolderResult(client.listWorkspaceEntries(cwd, path, tree = true))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                if (client.closed.isCompleted) throw CancellationException("Disconnected")
                                FolderResult(error = e.message ?: ui("无法读取目录"))
                            }
                        currentCoroutineContext().ensureActive()
                        if (client.closed.isCompleted) throw CancellationException("Disconnected")
                        // Drop removed or inaccessible subtrees, including cached search results.
                        val retained = folder.directories.mapTo(mutableSetOf()) { it.path }
                        for (old in folders[path]?.directories.orEmpty()) {
                            if (old.path !in retained) {
                                folders.keys.filter { it == old.path || it.startsWith(old.path + "/") }
                                    .forEach { folders.remove(it) }
                            }
                        }
                        folders[path] = folder
                        refreshed.add(path)
                        folder
                    }
            coroutineScope {
                for (child in result.directories) {
                    if (child.path in expanded && (hidden || !child.hidden)) launch { visit(child.path) }
                }
            }
        }
        visit(".")
    }

    fun visibleRows(position: ExplorerPosition): List<TreeRow> = buildList {
        val expanded = position.expanded
        val sort = position.sort
        val descending = position.descending
        val hidden = position.hidden
        fun appendFolder(parent: String, level: Int) {
            val folder = folders[parent]
            if (folder == null) {
                add(TreeRow.Status(parent, level, if (client == null) ui("已离线，暂无缓存") else ui("正在加载…")))
                return
            }
            if (folder.error != null) {
                add(TreeRow.Status(parent, level, folder.error, true))
                return
            }
            val children = folder.rows(sort, descending, hidden, level)
            if (children.isEmpty()) add(TreeRow.Status(parent, level, ui("空文件夹")))
            for (row in children) {
                add(row)
                if (row.entry.directory && row.key in expanded)
                    appendFolder(row.key, level + 1)
            }
        }
        appendFolder(".", 0)
    }
}

internal sealed class TreeRow(val key: String, val depth: Int) {
    class Item(val entry: ExplorerEntry, depth: Int) : TreeRow(entry.path, depth)

    class Status(parent: String, depth: Int, val message: String, val retry: Boolean = false) :
        TreeRow("/$parent", depth)
}

internal fun ExplorerTab.diffTarget(cwd: String, active: Boolean): String? =
    cwd.takeIf { this == ExplorerTab.Changes && active && it.isNotBlank() }

/**
 * A modern daemon assigns a fresh subscription ID. An update may be delivered before the RPC
 * coroutine resumes, so keep the latest early snapshot by ID.
 */
internal class ExplorerChanges(previous: ExplorerChanges? = null) {
    var branch: String by mutableStateOf(previous?.branch.orEmpty())
        private set

    var git: Boolean? by mutableStateOf(previous?.git)
        private set

    var files: List<Json>? by mutableStateOf(previous?.files)
        private set

    var fresh by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    private var id = ""
    private val early = mutableMapOf<String, Json>()

    fun accept(payload: Json) {
        val subscription = payload.str("subscriptionId")
        if (subscription.isBlank()) return
        if (id.isBlank()) {
            if (early.size < 4 || subscription in early) early[subscription] = payload
            return
        }
        if (subscription != id) return
        error =
            payload.problem()
                ?: when {
                    payload.optBoolean("diffTooLarge") -> ui("改动过大，主机无法返回完整差异")
                    !payload.has("files") -> ui("当前主机未返回文件列表")
                    else -> null
                }
        files = if (error == null) payload.rows("files").distinctBy { it.str("path") } else null
        fresh = error == null
    }

    fun start(initial: Json) {
        id = initial.str("subscriptionId")
        check(id.isNotBlank()) { ui("主机未返回改动订阅") }
        accept(early[id] ?: initial)
        early.clear()
    }

    suspend fun watch(client: Daemon, cwd: String) {
        try {
            val status = client.checkoutStatus(cwd)
            check(status.has("isGit")) { ui("当前主机不支持 Git 状态") }
            git = status.getBoolean("isGit")
            if (git != true) {
                files = null
                branch = ""
                return
            }
            branch = status.str("currentBranch", "Detached HEAD")
            observe({ client.subscribeWorkspaceDiff(cwd) }, client::release)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!client.closed.isCompleted) {
                files = null
                error = e.message ?: ui("无法读取改动")
            }
        } finally {
            early.clear()
        }
    }

    // Capture the daemon-assigned ID even if the user switches tabs mid-request.
    // Preserve the last readable snapshot, but never publish a cancelled response.
    internal suspend fun observe(subscribe: suspend () -> Json, release: (String) -> Unit) {
        currentCoroutineContext().ensureActive()
        val initial = withContext(NonCancellable) { subscribe() }
        val subscription = initial.str("subscriptionId")
        try {
            currentCoroutineContext().ensureActive()
            start(initial)
            awaitCancellation()
        } finally {
            fresh = false
            if (subscription.isNotBlank()) release(subscription)
        }
    }
}
