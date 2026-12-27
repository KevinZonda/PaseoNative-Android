package com.kevinzonda.paseo

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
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

private fun Json.sessionKey() = str("providerId") + "\u0000" + str("providerHandleId")

internal fun importSessionRows(pages: Map<String, Json>) =
    pages.flatMap { (provider, page) ->
        page.rows("entries").filter {
            it.str("providerId") == provider && it.str("providerHandleId").isNotBlank()
        }
    }.distinctBy { it.sessionKey() }.sortedByDescending { it.str("lastActivityAt") }

@Composable
internal fun ImportSessions(
    m: PaseoModel,
    client: Daemon,
    workspace: Json?,
    dismiss: () -> Unit,
    open: (Json) -> Unit,
) {
    val problem = importSessionProblem(m.info, workspace)
    val features = m.info.obj("features")
    var scoped by remember { mutableStateOf(workspace != null) }
    val cwd = if (scoped) workspace?.cwd else null
    var search by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<Json?>(null) }
    var importing by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
    var generation by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    fun current() =
        m.daemon === client && !client.closed.isCompleted &&
            (workspace == null || m.spaces.any { it.id == workspace.id && it.cwd == workspace.cwd })

    PaseoSheet(dismiss, title = ui("导入历史会话")) {
        if (problem != null) {
            Hint(problem, Modifier.padding(18.dp))
            return@PaseoSheet
        }
        if (importing) {
            BusyLine(Modifier.fillMaxWidth())
            Hint(ui("正在导入会话…"), Modifier.padding(18.dp))
            return@PaseoSheet
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                cwd ?: (client.host.name + ui(" · 全部目录")),
                Modifier.weight(1f),
                color = muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (workspace != null)
                LinkButton({ scoped = !scoped }) { Text(if (scoped) ui("全部目录") else ui("当前工作区")) }
            Action(I.Refresh, ui("刷新历史会话"), Modifier.size(40.dp)) {
                generation++
                failure = ""
            }
        }
        if (features.optBoolean("importSessionSearch"))
            Field(search, ui("搜索历史会话"), Modifier.padding(horizontal = 16.dp)) { search = it }
        else Hint(ui("更新主机后可搜索会话"), Modifier.padding(horizontal = 16.dp))
        if (failure.isNotBlank())
            Text(failure, Modifier.padding(16.dp), color = palette.error, maxLines = 3)
        Request(
            m, cwd, generation,
            load = {
                it.rpc("get_providers_snapshot_request",
                    json("cwd" to cwd?.takeIf { features.optBoolean("providersSnapshotCwd") }))
            },
        ) { snapshot ->
            val providers = remember(snapshot) { importProviders(snapshot) }
            if (providers.isEmpty()) Empty(I.History, ui("没有已启用的提供方"))
            else key(cwd, generation) {
                SessionResults(client, providers, cwd, search.trim()) { pending = it }
            }
        }
    }

    pending?.let { entry ->
        val details = listOf(entry.str("providerLabel"), entry.cwd,
            entry.str("title"), entry.str("firstPromptPreview"), entry.str("lastPromptPreview"))
            .filter { it.isNotBlank() }.distinct().joinToString("\n").take(550)
        Confirm(ui("导入并打开会话？"), details, { pending = null }, ui("导入")) {
            if (importing || !current()) return@Confirm
            importing = true
            failure = ""
            scope.launch {
                try {
                    check(current())
                    importSessionProblem(m.info, workspace)?.let { error(it) }
                    val fields = importSessionFields(entry, workspace, scoped)
                    val agent = existingImportedSession(m.agents, entry)
                        ?: importedSessionAgent(client.rpc("import_agent_request", fields, 120000))
                    if (current()) open(agent)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (current()) {
                        failure = ui("导入失败 · ") + (e.message ?: ui("请重试")).take(180)
                        importing = false
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionResults(
    client: Daemon,
    providers: Map<String, String>,
    cwd: String?,
    query: String,
    choose: (Json) -> Unit,
) {
    var selected by remember { mutableStateOf("") }
    if (providers.size > 1)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(10.dp)) {
            (mapOf("" to ui("全部")) + providers).forEach { (id, label) ->
                val active = selected == id
                Box(Modifier.clip(CircleShape).clickable { selected = id }
                    .semantics { this.selected = active }.padding(4.dp)) {
                    Tag(label, if (active) accent else muted)
                }
            }
        }
    val pages = remember(query) { mutableStateMapOf<String, Json>() }
    val errors = remember(query) { mutableStateMapOf<String, String>() }
    val retries = remember(query) { mutableStateMapOf<String, Int>() }
    var limit by remember(query) { mutableIntStateOf(15) }
    val completed = remember(query, limit) { mutableStateMapOf<String, Boolean>() }
    providers.keys.forEach { id ->
        key(id) {
            LaunchedEffect(query, limit, retries[id]) {
                errors.remove(id)
                completed.remove(id)
                if (query.isNotBlank()) delay(220)
                try {
                    val response = client.rpc("fetch_recent_provider_sessions_request",
                        recentSessionFields(id, cwd, query, limit), 100000)
                    val error = response.rows("providerErrors").find { it.str("provider") == id }
                    if (error != null) errors[id] = error.str("message", ui("加载失败"))
                    else pages[id] = response
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors[id] = e.message ?: ui("加载失败")
                }
                completed[id] = true
            }
        }
    }
    val visible = providers.filterKeys { selected.isEmpty() || selected == it }
    val results = pages.toMap().filterKeys { it in visible }
    val rows = remember(results) { importSessionRows(results) }
    val next = nextImportLimit(limit)
    val loading = visible.keys.any { it !in completed }
    val height = LocalWindowInfo.current.containerSize.height
    val max = with(LocalDensity.current) { (height * .46f).toDp() }.coerceIn(100.dp, 500.dp)
    val list = rememberLazyListState()
    LaunchedEffect(query, selected) { list.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = max), state = list) {
        visible.forEach { (id, label) ->
            errors[id]?.let { message ->
                item { Line(I.Refresh, ui("重试 · {0}", label), message.take(150)) {
                    errors.remove(id)
                    retries[id] = (retries[id] ?: 0) + 1
                } }
            }
        }
        if (loading) item { BusyLine(Modifier.fillMaxWidth()) }
        items(rows, key = { it.sessionKey() }) { entry ->
            val provider = entry.str("providerId")
            val first = entry.str("firstPromptPreview")
            val preview = entry.str("lastPromptPreview", first)
            Row(Modifier.fillMaxWidth().clickable { choose(entry) }.padding(16.dp)) {
                ProviderIcon(provider)
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(entry.str("title", first.ifBlank { ui("未命名会话") }),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (preview.isNotBlank())
                        Text(preview, fontSize = 14.sp, color = muted,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val meta = listOfNotNull(providers[provider], stamp(entry.str("lastActivityAt")),
                        entry.cwd.takeIf { cwd == null }).joinToString(" · ")
                    Text(meta, fontSize = 12.sp, color = muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (rows.isEmpty() && !loading && visible.keys.none { it in errors })
            item {
                val label = when {
                    query.isNotBlank() -> ui("没有匹配的会话")
                    results.values.any { it.optInt("filteredAlreadyImportedCount") > 0 } ->
                        ui("最近的会话均已导入")
                    else -> ui("暂无可导入的会话")
                }
                Empty(I.History, label)
            }
        if (!loading && next != null && results.values.any { (it.optJSONArray("entries")?.length() ?: 0) >= limit })
            item { Line(I.ExpandMore, ui("加载更多")) { limit = next } }
    }
}
