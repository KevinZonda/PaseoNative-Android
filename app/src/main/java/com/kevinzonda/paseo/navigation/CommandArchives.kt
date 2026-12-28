package com.kevinzonda.paseo.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.sessionArchives
import com.kevinzonda.paseo.core.protocol.workspaceArchives
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.design.I
import com.kevinzonda.paseo.design.Line
import com.kevinzonda.paseo.design.Section
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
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
                val page = client.workspaceArchives(query, rows.lastOrNull())
                val next = (rows + page.rows).distinctBy { it.str("workspaceId") }
                more = page.more && heads && next.size > rows.size
                truncated = page.more && !more
                rows = next
            } else {
                val page = client.sessionArchives(workspace, query, cursor)
                more = page.more
                cursor = page.cursor
                rows = (rows + page.rows).distinctBy { it.id }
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
    if (visible.isNotEmpty()) item { Section("$label  $name", Modifier.padding(horizontal = 12.dp)) }
    items(visible) { row ->
        val detail =
            if (sessions) listOf(row.str("provider"), row.cwd)
            else listOf(row.str("projectName"), row.str("branch"), row.rows("agents").lastOrNull()?.title.orEmpty())
        val time = row.str("archivedAt").take(10)
        Line(
            I.Unarchive,
            row.title,
            (listOf(name, time) + detail).filter { it.isNotBlank() }.joinToString("  "),
        ) { restore(row) }
    }
    item {
        when {
            source.loading -> Line(I.History, ui("搜索中…"), "$name  $label")
            source.failure.isNotBlank() ->
                Line(I.Refresh, ui("重试 {0}", name), source.failure) { source.attempt++ }
            compact && (source.more || visible.size < source.rows.size) ->
                Line(I.ExpandMore, ui("查看全部归档"), name, click = showAll)
            source.more -> Line(I.ExpandMore, ui("加载更多"), "$name  $label") { source.attempt++ }
            source.truncated -> Line(I.Info, ui("请缩小搜索范围"), ui("{0} 不支持继续加载", name))
        }
    }
}
