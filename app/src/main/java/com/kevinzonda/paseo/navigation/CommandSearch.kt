package com.kevinzonda.paseo.navigation

import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.feature.tools.*
import org.json.JSONArray

internal data class CommandWorkspace(
    val host: Host,
    val workspace: Json,
    val agent: Json?,
    val offline: Boolean,
)

internal fun commandWords(query: String) = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }

internal fun List<String>.matchesCommand(fields: List<String>) =
    all { word -> fields.any { it.contains(word, ignoreCase = true) } }

/** Join only within one host. A query may match both a project and a conversation title. */
internal fun commandWorkspaces(
    host: Host,
    spaces: List<Json>,
    agents: List<Json>,
    offline: Boolean,
    cached: Set<String>,
    words: List<String>,
): List<CommandWorkspace> {
    val bySpace =
        agents.filter { (!offline || it.id in cached) && it.str("archivedAt").isBlank() }
            .groupBy { it.str("workspaceId") }
    return buildList {
        for (work in spaces) {
            if (work.id.isBlank()) continue
            val sessions = bySpace[work.id].orEmpty()
            if (offline && sessions.isEmpty()) continue
            val fields =
                listOf(host.name, work.title, work.str("projectDisplayName"), work.str("branch"), work.cwd) +
                    work.values("labels")
            val workspaceMatch = words.matchesCommand(fields)
            val before = size
            if (words.isNotEmpty()) {
                for (agent in sessions) {
                    // A matching project alone must not turn every child into a chat hit.
                    val matches = if (workspaceMatch) words.any { agent.title.contains(it, true) }
                    else words.matchesCommand(fields + listOf(agent.title, agent.str("provider"), agent.str("model")))
                    if (matches)
                        add(CommandWorkspace(host, work, agent, offline))
                }
            }
            if (workspaceMatch && (!offline || size == before))
                add(CommandWorkspace(host, work, if (offline) sessions.first() else null, offline))
        }
    }
}

internal fun commandGroups(results: List<CommandWorkspace>, words: List<String>):
    Pair<List<CommandWorkspace>, List<CommandWorkspace>> {
    val (chats, spaces) = results.partition { it.agent != null }
    if (words.isEmpty()) return chats to spaces
    val query = words.joinToString(" ")
    return chats.sortedBy { row ->
        val title = requireNotNull(row.agent).title
        when {
            title.equals(query, true) -> 0
            words.all { title.contains(it, true) } -> 1
            else -> 2
        }
    } to spaces
}

internal data class CenterAction(val label: String, val page: Page?, val aliases: String = "")

internal fun centerActions(
    online: Boolean,
    workspace: Boolean,
    conversation: Boolean,
    info: Json = Json(),
) = buildList {
    if (online) {
        if (info.workspaceAllows("workspace.write", hub = true))
            add(CenterAction(ui("新建会话"), Page.NewChat, "new agent chat"))
        if (workspace && info.workspaceAllows("workspace.read")) {
            add(CenterAction(ui("搜索文件"), null, "search files"))
            add(CenterAction(ui("浏览文件"), Page.Files))
            add(CenterAction(ui("查看改动"), Page.Git, ui("diff 分支")))
            add(CenterAction(ui("打开终端"), Page.Terminal))
            add(CenterAction(ui("工作区脚本"), Page.Scripts))
        }
        if (conversation && info.workspaceAllows("daemon.read"))
            add(CenterAction(ui("斜杠命令"), Page.Commands, "/ slash"))
        if (info.workspaceAllows("workspace.read", hub = true))
            add(CenterAction(ui("浏览主机归档"), Page.Archive, ui("归档会话")))
        if (info.workspaceAllows("automation.manage"))
            add(CenterAction(ui("计划任务"), Page.Schedules, ui("定时")))
        if (info.workspaceAllows("daemon.read") || info.workspaceAllows("daemon.manage"))
            add(CenterAction(ui("插件管理"), Page.Plugins))
        if (info.workspaceAllows("daemon.read")) add(CenterAction(ui("查看用量"), Page.Usage, ui("配额")))
    }
    if (conversation) add(CenterAction(ui("查找消息"), Page.Search, ui("搜索消息 会话正文")))
    add(CenterAction(ui("主机管理"), Page.Hosts, ui("连接")))
    add(CenterAction(ui("设置"), Page.Settings, ui("偏好")))
}

internal fun archivedWorkspaceQuery(query: String, before: Json?) =
    json("limit" to 50, "query" to query.ifBlank { null }, "before" to before)

internal fun archivedSessionQuery(workspace: String, query: String, cursor: String?) =
    json(
        "filter" to json(
            "workspaceId" to workspace,
            "archivedOnly" to true,
            "excludeSubagents" to true,
        ),
        "search" to query.ifBlank { null },
        "sort" to JSONArray().put(json("key" to "archived_at", "direction" to "desc")),
        "page" to json("limit" to 50, "cursor" to cursor),
    )

internal fun archivedSessions(data: Json, workspace: String) =
    data.rows("entries").map { it.obj("agent") }.filter {
        it.id.isNotBlank() && it.str("workspaceId") == workspace && it.str("archivedAt").isNotBlank()
    }
