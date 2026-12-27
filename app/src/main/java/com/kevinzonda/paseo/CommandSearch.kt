package com.kevinzonda.paseo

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
            if (words.matchesCommand(fields)) {
                add(CommandWorkspace(host, work, if (offline) sessions.first() else null, offline))
            } else {
                for (agent in sessions) {
                    val extra = listOf(agent.title, agent.str("provider"), agent.str("model"))
                    if (words.matchesCommand(fields + extra))
                        add(CommandWorkspace(host, work, agent, offline))
                }
            }
        }
    }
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
            add(CenterAction("新建会话", Page.NewChat, "new agent chat"))
        if (workspace && info.workspaceAllows("workspace.read")) {
            add(CenterAction("搜索文件", null, "search files"))
            add(CenterAction("浏览文件", Page.Files))
            add(CenterAction("查看改动", Page.Git, "diff 分支"))
            add(CenterAction("打开终端", Page.Terminal))
            add(CenterAction("工作区脚本", Page.Scripts))
        }
        if (conversation && info.workspaceAllows("daemon.read"))
            add(CenterAction("斜杠命令", Page.Commands, "/ slash"))
        if (info.workspaceAllows("workspace.read", hub = true))
            add(CenterAction("浏览主机归档", Page.Archive, "归档会话"))
        if (info.workspaceAllows("automation.manage"))
            add(CenterAction("计划任务", Page.Schedules, "定时"))
        if (info.workspaceAllows("daemon.read") || info.workspaceAllows("daemon.manage"))
            add(CenterAction("插件管理", Page.Plugins))
        if (info.workspaceAllows("daemon.read")) add(CenterAction("查看用量", Page.Usage, "配额"))
    }
    if (conversation) add(CenterAction("查找消息", Page.Search, "搜索消息 会话正文"))
    add(CenterAction("主机管理", Page.Hosts, "连接"))
    add(CenterAction("设置", Page.Settings, "偏好"))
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
