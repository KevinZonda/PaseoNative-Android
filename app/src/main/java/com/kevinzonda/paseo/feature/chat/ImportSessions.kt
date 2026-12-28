package com.kevinzonda.paseo.feature.chat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.provider.ProviderIcon
import com.kevinzonda.paseo.ui.OptionPicker
import com.kevinzonda.paseo.ui.PickerOption
import com.kevinzonda.paseo.ui.Request
import kotlinx.coroutines.*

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

    PaseoSheet(
        dismiss, title = ui("导入历史会话"),
        trailing = if (problem == null && !importing) sheetAction(I.Refresh, ui("刷新历史会话")) {
            generation++
            failure = ""
        } else null,
    ) {
        if (problem != null) {
            Hint(problem, Modifier.padding(18.dp))
            return@PaseoSheet
        }
        if (importing) {
            BusyLine(Modifier.fillMaxWidth())
            Hint(ui("正在导入会话…"), Modifier.padding(18.dp))
            return@PaseoSheet
        }
        if (workspace != null)
            SelectRow("", listOf(ui("当前工作区"), ui("全部目录")), if (scoped) 0 else 1) {
                scoped = it == 0
            }
        Text(
            cwd ?: (client.host.name + ui("（全部目录）")),
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            color = muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (features.optBoolean("importSessionSearch"))
            SearchField(search, ui("搜索历史会话")) { search = it }
        else Hint(ui("更新主机后可搜索会话"), Modifier.padding(horizontal = 16.dp))
        if (failure.isNotBlank())
            Text(failure, Modifier.padding(16.dp), color = palette.error, maxLines = 3)
        Request(
            m, cwd, generation,
            load = { it.importableProviders(cwd, features) },
        ) { providers ->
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
                    val agent = client.importSession(m.agents, entry, workspace, scoped)
                    if (current()) open(agent)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (current()) {
                        failure = ui("导入失败，") + (e.message ?: ui("请重试")).take(180)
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
    if (providers.size > 1) {
        val options = listOf(PickerOption("", ui("全部"))) +
            providers.map { (id, label) -> PickerOption(id, label) }
        if (useFloatingControls())
            FilterTabs(options.map { it.label }, options.indexOfFirst { it.id == selected }.coerceAtLeast(0)) {
                selected = options[it].id
            }
        else OptionPicker(ui("提供方"), selected, options) { selected = it }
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
                    pages[id] = client.recentProviderSessions(id, cwd, query, limit)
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
                item { Line(I.Refresh, ui("重试 {0}", label), message.take(150)) {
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
            val title = entry.str("title", first.ifBlank { ui("未命名会话") })
            Row(Modifier.fillMaxWidth().clickable { choose(entry) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                ProviderIcon(provider)
                Column(Modifier.weight(1f).padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, fontWeight = FontWeight.Medium, fontSize = 15.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (preview.isNotBlank() && preview != title)
                        Text(preview, fontSize = 13.sp, lineHeight = 18.sp, color = muted,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val meta = listOfNotNull(providers[provider], stamp(entry.str("lastActivityAt")),
                        entry.cwd.takeIf { cwd == null }).joinToString("  ")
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
