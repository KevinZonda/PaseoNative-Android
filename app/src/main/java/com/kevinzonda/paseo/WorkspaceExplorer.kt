package com.kevinzonda.paseo

import androidx.compose.runtime.*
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
    var tab by mutableStateOf(ExplorerTab.Files)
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

internal class ExplorerHistory {
    private val positions =
        object : LinkedHashMap<WorkspaceKey, ExplorerPosition>(16, .75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<WorkspaceKey, ExplorerPosition>?
            ) = size > 32
        }

    fun position(key: WorkspaceKey) = positions.getOrPut(key) { ExplorerPosition() }

    fun forget(host: String) {
        positions.keys.removeAll { it.host == host }
        reviews.keys.removeAll { it.owner.host == host }
    }

    private val reviews = mutableMapOf<ReviewKey, ReviewDraft>()

    fun review(key: ReviewKey) = reviews.getOrPut(key) { ReviewDraft() }

    // A Git operation can outlive the surface that started it.
    val gitWrites = mutableStateMapOf<WorkspaceKey, Boolean>()

    var feed: ExplorerChanges? = null
}

internal fun workspacePath(raw: String, cwd: String): String? {
    val root = cwd.replace('\\', '/').trimEnd('/') + "/"
    val normalized = raw.replace('\\', '/').trimEnd('/')
    val windows = root.getOrNull(1) == ':' || root.startsWith("//")
    val path =
        if (normalized.startsWith(root, ignoreCase = windows)) normalized.drop(root.length)
        else normalized.removePrefix("./")
    if (
        path.isEmpty() ||
            path.startsWith('/') ||
            path.getOrNull(1) == ':' ||
            path.any { it == '\u0000' } ||
            path.split('/').any { it.isEmpty() || it == "." || it == ".." }
    )
        return null
    return path
}

internal data class ExplorerEntry(
    val path: String,
    val directory: Boolean,
    val size: Long,
    val modified: String,
) {
    val name = path.substringAfterLast('/')
    val parent = path.substringBeforeLast('/', ".")
    val hidden = path.split('/').any { it.startsWith('.') }

    fun asJson() =
        json("path" to path, "name" to name, "kind" to if (directory) "directory" else "file")
}

internal fun normalizeEntries(rows: List<Json>, cwd: String, parent: String? = null) =
    rows
        .mapNotNull { row ->
            val path = workspacePath(row.str("path"), cwd) ?: return@mapNotNull null
            if (parent != null && path.substringBeforeLast('/', ".") != parent)
                return@mapNotNull null
            if (row.str("kind") !in listOf("file", "directory")) return@mapNotNull null
            ExplorerEntry(
                path,
                row.str("kind") == "directory",
                row.optLong("size"),
                row.str("modifiedAt"),
            )
        }
        .distinctBy { it.path }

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
    return entries
        .filter { showHidden || !it.hidden }
        .sortedWith(
            compareBy<ExplorerEntry> { !it.directory }
                .then(if (descending) order.reversed() else order)
        )
}

internal data class FolderResult(
    val entries: List<ExplorerEntry> = emptyList(),
    val error: String? = null,
)

internal class WorkspaceTree(private val client: Daemon, private val cwd: String) {
    private val permits = Semaphore(4)
    private val folders = mutableStateMapOf<String, FolderResult>()
    var ready by mutableStateOf(false)
        private set

    val root
        get() = folders["."]

    fun canCreateAt(path: String) = folders[path]?.error == null && path in folders

    suspend fun load(expanded: Set<String>, hidden: Boolean) {
        // Visit only expanded children still present on the host. A stale path from a
        // deleted folder or another workspace cannot initiate an arbitrary read.
        suspend fun visit(path: String) {
            val result =
                folders[path]
                    ?: permits.withPermit {
                        val folder =
                            try {
                                val response =
                                    client.rpc(
                                        "file_explorer_request",
                                        json("cwd" to cwd, "path" to path, "mode" to "list"),
                                    )
                                val entries =
                                    response.optJSONObject("directory")?.rows("entries")
                                        ?: error(ui("当前主机不支持读取目录"))
                                FolderResult(
                                    withContext(Dispatchers.Default) {
                                        normalizeEntries(entries, cwd, path)
                                    }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                FolderResult(error = e.message ?: ui("无法读取目录"))
                            }
                        folders[path] = folder
                        folder
                    }
            coroutineScope {
                result.entries
                    .filter { it.directory && it.path in expanded && (hidden || !it.hidden) }
                    .forEach { launch { visit(it.path) } }
            }
        }
        visit(".")
        ready = true
    }

    fun visibleRows(position: ExplorerPosition): List<TreeRow> = buildList {
        fun appendFolder(parent: String, level: Int) {
            val folder = folders[parent]
            if (folder == null) {
                add(TreeRow.Status(parent, level, ui("正在加载…")))
                return
            }
            if (folder.error != null) {
                add(TreeRow.Status(parent, level, folder.error, true))
                return
            }
            val children =
                sortedEntries(folder.entries, position.sort, position.descending, position.hidden)
            if (children.isEmpty()) add(TreeRow.Status(parent, level, ui("空文件夹")))
            for (entry in children) {
                add(TreeRow.Item(entry, level))
                if (entry.directory && entry.path in position.expanded)
                    appendFolder(entry.path, level + 1)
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

internal suspend fun Daemon.findWorkspaceFiles(cwd: String, query: String): List<ExplorerEntry> {
    val reply =
        rpc(
            "directory_suggestions_request",
            json(
                "cwd" to cwd,
                "query" to query,
                "includeFiles" to true,
                "includeDirectories" to true,
                "limit" to 100,
            ),
        )
    check(reply.has("entries")) { ui("当前主机不支持文件搜索") }
    return normalizeEntries(reply.rows("entries"), cwd)
}

/**
 * A modern daemon assigns a fresh subscription ID. An update may be delivered before the RPC
 * coroutine resumes, so keep the latest early snapshot by ID.
 */
internal class ExplorerChanges {
    var branch by mutableStateOf("")
        private set

    var git by mutableStateOf<Boolean?>(null)
        private set

    var files by mutableStateOf<List<Json>?>(null)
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
    }

    fun start(initial: Json) {
        id = initial.str("subscriptionId")
        check(id.isNotBlank()) { ui("主机未返回改动订阅") }
        accept(early[id] ?: initial)
        early.clear()
    }

    suspend fun watch(client: Daemon, cwd: String) {
        try {
            val status = client.rpc("checkout_status_request", json("cwd" to cwd))
            check(status.has("isGit")) { ui("当前主机不支持 Git 状态") }
            git = status.getBoolean("isGit")
            if (git != true) return
            branch = status.str("currentBranch", "Detached HEAD")
            // Capture the daemon-assigned ID even if the drawer closes while the
            // request is in flight. Never release on a replacement connection.
            withContext(NonCancellable) {
                start(
                    client.rpc(
                        "subscribe_checkout_diff_request",
                        json("cwd" to cwd, "compare" to json("mode" to "uncommitted")),
                    )
                )
            }
            awaitCancellation()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: ui("无法读取改动")
        } finally {
            if (id.isNotEmpty())
                runCatching {
                    client.send(
                        "subscription.release.request",
                        json("subscriptionId" to id, "requestId" to uuid()),
                    )
                }
        }
    }
}
