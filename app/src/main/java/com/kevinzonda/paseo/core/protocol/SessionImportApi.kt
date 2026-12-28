package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import org.json.JSONArray

internal fun importSessionProblem(info: Json, workspace: Json?): String? {
    val features = info.obj("features")
    val permissions = info.values("permissions")
    return when {
        !info.isNull("permissions") &&
            ("workspace.read" !in permissions || "workspace.write" !in permissions ||
                ("daemon.read" !in permissions && "hub.execute" !in permissions)) ->
            ui("当前连接没有读取提供方和读写工作区所需的权限")
        !features.optBoolean("providersSnapshot") -> ui("请更新主机以导入历史会话")
        workspace == null -> null
        workspace.id.isBlank() || workspace.cwd.isBlank() -> ui("工作区缺少目录信息")
        !features.optBoolean("importSessionWorkspaceTarget") -> ui("请更新主机以导入到指定工作区")
        else -> null
    }
}

internal fun nextImportLimit(current: Int): Int? =
    listOf(15, 45, 90, 200).firstOrNull { it > current }

internal fun recentSessionFields(provider: String, cwd: String?, query: String, limit: Int) =
    json(
        "providers" to JSONArray().put(provider),
        "cwd" to cwd,
        "query" to query.trim().ifBlank { null },
        "limit" to limit,
    )

private fun importPath(path: String): String {
    val normalized = path.replace('\\', '/')
    if (!normalized.startsWith("//") && !Regex("^[a-zA-Z]:/").containsMatchIn(normalized))
        return path.trimEnd('/').ifEmpty { "/" }
    return normalized.lowercase().replaceFirst(Regex("^//\\?/unc/"), "//")
        .removePrefix("//?/").trimEnd('/')
}

internal fun importSessionFields(entry: Json, workspace: Json?, scoped: Boolean): Json {
    val provider = entry.str("providerId")
    val handle = entry.str("providerHandleId")
    require(provider.isNotBlank() && handle.isNotBlank() && entry.cwd.isNotBlank()) {
        ui("会话缺少提供方、标识或工作目录")
    }
    // Only scoped listings have already been matched by the host using real paths.
    val target = workspace?.takeIf { scoped || importPath(it.cwd) == importPath(entry.cwd) }
    return json(
        "providerId" to provider,
        "providerHandleId" to handle,
        "cwd" to entry.cwd,
        "workspaceId" to target?.id,
    )
}

internal fun importedSessionAgent(reply: Json): Json {
    reply.problem()?.let { error(it) }
    val agent = reply.obj("agent")
    check(reply.str("status") == "agent_resumed" && agent.id.isNotBlank()) {
        ui("主机没有返回导入后的会话，请刷新工作区")
    }
    return agent
}

// A live update may have arrived since the list loaded. The daemon also checks shared
// provider stores and serializes imports, including races with other clients.
internal fun existingImportedSession(agents: List<Json>, entry: Json): Json? =
    agents.find { agent ->
        val handle = agent.obj("persistence")
        val id = entry.str("providerHandleId")
        agent.str("archivedAt").isBlank() && agent.str("provider") == entry.str("providerId") &&
            id.isNotBlank() && (handle.str("sessionId") == id || handle.str("nativeHandle") == id)
    }

internal fun importProviders(snapshot: Json) =
    snapshot.rows("entries")
        .filter { it.optBoolean("enabled", true) && it.str("provider").isNotBlank() }
        .associate { it.str("provider") to it.str("label", it.str("provider")) }

internal fun Json.sessionKey() = str("providerId") + "\u0000" + str("providerHandleId")

internal fun importSessionRows(pages: Map<String, Json>) =
    pages.flatMap { (provider, page) ->
        page.rows("entries").filter {
            it.str("providerId") == provider && it.str("providerHandleId").isNotBlank()
        }
    }.distinctBy { it.sessionKey() }.sortedByDescending { it.str("lastActivityAt") }

internal suspend fun Daemon.importableProviders(cwd: String?, features: Json) =
    importProviders(providerSnapshot(cwd?.takeIf { features.optBoolean("providersSnapshotCwd") }))

internal suspend fun Daemon.recentProviderSessions(id: String, cwd: String?, query: String, limit: Int): Json {
    val page = rpc("fetch_recent_provider_sessions_request", recentSessionFields(id, cwd, query, limit), 100000)
    page.rows("providerErrors").find { it.str("provider") == id }?.let {
        error(it.str("message", ui("加载失败")))
    }
    return page
}

internal suspend fun Daemon.importSession(
    agents: List<Json>,
    entry: Json,
    workspace: Json?,
    scoped: Boolean,
): Json {
    val fields = importSessionFields(entry, workspace, scoped)
    return existingImportedSession(agents, entry)
        ?: importedSessionAgent(rpc("import_agent_request", fields, 120000))
}
