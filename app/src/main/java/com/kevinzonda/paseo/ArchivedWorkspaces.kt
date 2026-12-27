package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray

// Pre-list hosts only expose archives through agent history. Never infer a workspace
// archive from a single archived chat in an active workspace.
internal fun archivedFromHistory(entries: List<Json>, active: Set<String>): List<Json> =
    entries.groupBy { it.obj("agent").str("workspaceId") }.mapNotNull { (id, rows) ->
        if (id.isBlank() || id in active) return@mapNotNull null
        val agents = rows.map { it.obj("agent") }
        val latest = agents.maxOf { it.str("archivedAt") }
        if (latest.isBlank()) return@mapNotNull null
        val project = rows.first().obj("project")
        json(
            "workspaceId" to id,
            "name" to project.str("workspaceName", agents.first().cwd.ifBlank { id }),
            "projectName" to project.str("projectName"),
            "branch" to project.obj("checkout").str("currentBranch"),
            "agents" to JSONArray(agents),
            "archivedAt" to latest,
        )
    }.sortedByDescending { it.str("archivedAt") }

private fun archiveOverview(row: Json) =
    listOf(row.str("projectName"), row.str("branch"), stamp(row.str("archivedAt")))
        .filter { it.isNotBlank() }.joinToString(" · ")

@Composable
internal fun ArchivedWorkspaces(m: PaseoModel, query: String) {
    val c = m.daemon
    val features = m.info.obj("features")
    val listing = features.optBoolean("workspaceArchiveList")
    if (c == null || (!listing && !features.optBoolean("agentHistorySearch"))) {
        Empty(I.Archive, if (c == null) ui("请先连接主机") else ui("主机不支持列出归档工作区"))
        return
    }
    var selected by remember(c, query) { mutableStateOf<Json?>(null) }
    var before by remember(c, query) { mutableStateOf<Json?>(null) }
    var earlier by remember(c, query) { mutableStateOf(listOf<Json>()) }
    Request(m, c, query, before, load = {
        delay(240)
        if (listing) it.rpc(
            "workspace.archive.list.request",
            json("limit" to 200, "query" to query.ifBlank { null }, "before" to before),
        )
        else it.rpc(
            "fetch_agent_history_request",
            json(
                "search" to query.ifBlank { null },
                "sort" to JSONArray().put(json("key" to "updated_at", "direction" to "desc")),
                "page" to json("limit" to 200),
            ),
        )
    }) { reply ->
        val page = if (listing) reply.rows("workspaces")
        else archivedFromHistory(reply.rows("entries"), m.spaces.map { it.id }.toSet())
        val rows = (earlier + page).distinctBy { it.str("workspaceId") }
        LazyColumn {
            if (!listing)
                item { Hint(ui("旧版主机仅可从最近 200 条匹配的会话记录推断归档工作区。"), Modifier.padding(16.dp)) }
            if (rows.isEmpty()) item { Empty(I.Archive, ui("暂无归档工作区")) }
            items(rows, key = { it.str("workspaceId") }) { w ->
                Line(I.FolderOpen, w.title, archiveOverview(w)) { selected = w }
            }
            if (reply.optBoolean("hasMore") && page.isNotEmpty()) item {
                if (features.optBoolean("archiveHeads") && rows.size > earlier.size)
                    Line(I.History, ui("加载更早的工作区")) {
                        val last = page.last()
                        earlier = rows
                        before = json("archivedAt" to last.str("archivedAt"), "workspaceId" to last.str("workspaceId"))
                    }
                else Hint(ui("请缩小搜索范围以查看更早的归档。"), Modifier.padding(16.dp))
            }
        }
    }
    selected?.let { RestoreWorkspaceDialog(m, it) { selected = null } }
}

internal fun workspaceRecoveryDescription(state: Json, id: String): String {
    check(id.isNotBlank() && state.str("workspaceId") == id) { ui("恢复目标与所选工作区不符") }
    check(state.str("kind") == "recoverable") { state.str("message", ui("此工作区无法恢复")) }
    return when (state.str("action")) {
        "restore" -> ui("将从分支重建工作树，可能执行项目配置的脚本。已删除的未提交改动无法恢复。")
        "recreate_directory" -> ui("将重建空目录，原目录中已删除的文件无法恢复。")
        "unarchive" -> ui("将重新启用该工作区并使用原有目录。")
        else -> error(ui("当前版本不支持此恢复方式"))
    }
}

private suspend fun PaseoModel.restoreArchivedWorkspace(c: Daemon, archived: Json) {
    val id = archived.str("workspaceId")
    if (info.obj("features").optBoolean("workspaceArchiveList")) {
        val latest = c.rpc(
            "workspace.archive.list.request",
            json("workspaceId" to id, "limit" to 1, "includeBackground" to true),
        ).rows("workspaces").singleOrNull()
        check(latest?.str("workspaceId") == id && latest.str("archivedAt") == archived.str("archivedAt")) {
            ui("归档记录已变化，请重新搜索")
        }
    }
    if (daemon !== c) return
    val response = c.rpc("workspace.recovery.restore.request", json("workspaceId" to id), 120000)
    if (daemon !== c) return
    check(response.str("workspaceId") == id && response.optBoolean("accepted")) { ui("主机未确认恢复") }
    refresh(c)
}

private fun PaseoModel.enterRestoredWorkspace(archived: Json) {
    val id = archived.str("workspaceId")
    val restored = agents.filter { it.str("workspaceId") == id }
    val last = archived.rows("agents").firstOrNull()?.id
    val agent = restored.find { it.id == last } ?: restored.firstOrNull()
    if (agent != null) open(agent)
    else {
        home()
        workspaceId = id
        navigate(Page.NewChat)
    }
}

@Composable
internal fun RestoreWorkspaceDialog(m: PaseoModel, archived: Json, dismiss: () -> Unit) {
    val c = remember(archived) { m.daemon }
    val id = archived.str("workspaceId")
    if (c == null || c !== m.daemon || id.isBlank()) {
        LaunchedEffect(Unit) { dismiss() }
        return
    }
    val guard = navigationGuard(m)
    var busy by remember(c, id) { mutableStateOf(false) }
    var problem by remember(c, id) { mutableStateOf("") }
    var visible by remember(c, id) { mutableStateOf(true) }
    DisposableEffect(c, id) { onDispose { visible = false } }
    Sheet(ui("恢复工作区？"), dismiss) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${c.host.name} · ${archived.title}")
            Hint(archiveOverview(archived) + "\n" + id)
            archived.rows("agents").firstOrNull()?.let { Hint(ui("最近会话 · ") + it.title) }
            when {
                !m.info.obj("features").optBoolean("workspaceRecovery") -> Hint(ui("主机不支持恢复工作区"))
                !m.info.workspaceAllows("workspace.manage", hub = true) -> Hint(ui("当前账号没有恢复工作区的权限"))
                busy -> Hint(ui("正在恢复…"))
                problem.isNotBlank() -> Text(problem, color = palette.error)
                else -> Request(m, c, id, load = {
                    val state = it.rpc("workspace.recovery.inspect.request", json("workspaceId" to id)).obj("state")
                    json("message" to workspaceRecoveryDescription(state, id))
                }) { result ->
                    Text(result.str("message"))
                    Cta(ui("恢复并打开工作区")) {
                        guard {
                            if (busy || m.daemon !== c) return@guard
                            busy = true
                            m.act {
                                try {
                                    m.restoreArchivedWorkspace(c, archived)
                                    if (!visible || m.daemon !== c) return@act
                                    check(m.spaces.any { it.id == id }) { ui("工作区已恢复，请刷新列表") }
                                    dismiss()
                                    guard { m.enterRestoredWorkspace(archived) }
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    if (m.daemon === c) {
                                        problem = e.message ?: ui("工作区恢复失败")
                                        if (!visible) m.error = problem
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }
                }
            }
            Line(I.Close, if (busy) ui("关闭，恢复将继续") else ui("关闭"), click = dismiss)
        }
    }
}
