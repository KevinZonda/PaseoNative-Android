package com.kevinzonda.paseo

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One independent cursor per host and archive type. Never merge pages across connections. */
internal class CommandArchives(
    val client: Daemon,
    val workspace: String?,
    private val query: String,
    private val heads: Boolean,
) {
    var attempt by mutableIntStateOf(0)
    var loading by mutableStateOf(true)
    var failure by mutableStateOf("")
    var rows by mutableStateOf(emptyList<Json>())
    var more by mutableStateOf(false)
    var truncated by mutableStateOf(false)
    private var cursor: String? = null

    private val lock = Mutex()

    suspend fun start() {
        if (!heads) {
            load()
            return
        }
        delay(250)
        try {
            client.archiveEvents.watch(client, workspace) { head ->
                lock.withLock {
                    cursor = null
                    failure = ""
                    more = false
                    truncated = false
                    val snapshot = head.rowsOrNull(query)
                    rows = snapshot.orEmpty()
                    if (snapshot == null) page() else loading = false
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Some hosts advertise archive heads but cannot serve this partition.
            load()
        }
    }

    suspend fun load() = lock.withLock { page() }

    private suspend fun page() {
        failure = ""
        loading = true
        try {
            if (!heads && rows.isEmpty()) delay(250)
            if (workspace == null) {
                val before = rows.lastOrNull()?.let {
                    json("archivedAt" to it.str("archivedAt"), "workspaceId" to it.str("workspaceId"))
                }
                val data = client.rpc("workspace.archive.list.request", archivedWorkspaceQuery(query, before))
                check(data.has("workspaces")) { ui("主机未返回归档工作区") }
                val page = data.rows("workspaces").filter {
                    it.str("workspaceId").isNotBlank() && it.str("archivedAt").isNotBlank()
                }
                val next = (rows + page).distinctBy { it.str("workspaceId") }
                more = data.optBoolean("hasMore") && heads && next.size > rows.size
                truncated = data.optBoolean("hasMore") && !more
                rows = next
            } else {
                val data = client.rpc("fetch_agent_history_request", archivedSessionQuery(workspace, query, cursor))
                check(data.has("entries")) { ui("主机未返回归档会话") }
                val page = data.obj("pageInfo")
                val next = page.str("nextCursor")
                more = page.optBoolean("hasMore") && next.isNotBlank() && next != cursor
                cursor = next
                rows = (rows + archivedSessions(data, workspace)).distinctBy { it.id }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.message ?: ui("加载失败")
        } finally {
            loading = false
        }
    }
}

@Composable
internal fun commandArchives(client: Daemon, workspace: String?, query: String, heads: Boolean): CommandArchives {
    val source = remember(client, workspace, query, heads) { CommandArchives(client, workspace, query, heads) }
    LaunchedEffect(source) { source.start() }
    LaunchedEffect(source, source.attempt) { if (source.attempt > 0) source.load() }
    return source
}

internal fun LazyListScope.archiveSection(
    source: CommandArchives,
    compact: Boolean,
    showAll: () -> Unit,
    restore: (Json) -> Unit,
) {
    val sessions = source.workspace != null
    val name = source.client.host.name
    val label = if (sessions) ui("当前工作区的归档会话") else ui("归档工作区")
    val visible = if (compact) source.rows.take(3) else source.rows
    if (visible.isNotEmpty()) item { Section("$label · $name", Modifier.padding(horizontal = 12.dp)) }
    items(visible) { row ->
        val detail =
            if (sessions) listOf(row.str("provider"), row.cwd)
            else listOf(row.str("projectName"), row.str("branch"), row.rows("agents").lastOrNull()?.title.orEmpty())
        val time = row.str("archivedAt").take(10)
        Line(
            I.Unarchive,
            row.title,
            (listOf(name, time) + detail).filter { it.isNotBlank() }.joinToString(" · "),
        ) { restore(row) }
    }
    item {
        when {
            source.loading -> Line(I.History, ui("搜索中…"), "$name · $label")
            source.failure.isNotBlank() ->
                Line(I.Refresh, ui("{0} · 重试", name), source.failure) { source.attempt++ }
            compact && (source.more || visible.size < source.rows.size) ->
                Line(I.ExpandMore, ui("查看全部归档"), name, click = showAll)
            source.more -> Line(I.ExpandMore, ui("加载更多"), "$name · $label") { source.attempt++ }
            source.truncated -> Line(I.Info, ui("请缩小搜索范围"), ui("{0} · 主机不支持继续加载", name))
        }
    }
}
