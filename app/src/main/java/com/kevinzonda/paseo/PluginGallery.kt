package com.kevinzonda.paseo

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class PluginTab(private val source: String) {
    Installed("已安装"), Browse("目录"), Updates("检查更新");

    val label get() = ui(source)
}

@Composable
internal fun PluginGallery(m: PaseoModel) {
    val client = m.daemon
    val access = remember(m.info) { PluginAccess(m.info) }
    key(m.active?.uid, client, access) {
        var tab by remember { mutableStateOf(PluginTab.Installed) }
        var refresh by remember { mutableIntStateOf(0) }
        var pending by remember { mutableStateOf<PluginChange?>(null) }
        var busy by remember { mutableStateOf(false) }
        var catalog by remember { mutableStateOf(false) }
        var source by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val host = m.active?.name.orEmpty()
        val ask: (PluginChange) -> Unit = { if (!busy) pending = it }

        Screen(m, ui("插件 · {0}", host), buttons = {
            if (!busy && client != null) {
                if (access.catalog) Action(I.Code, ui("客户端插件目录")) { catalog = true }
                if (access.installDirectory)
                    Action(I.Add, ui("从来源安装")) { source = true }
                Action(I.Refresh, ui("刷新")) { refresh++ }
            }
        }) {
            when {
                client == null -> Empty(I.Extension, ui("主机已断开"), m.status)
                !access.manage && !access.read -> Empty(I.Extension, ui("没有读取插件的权限"))
                !access.supports("pluginManagement") -> Empty(I.Extension, ui("请升级主机以管理插件"))
                busy -> Empty(I.Extension, ui("正在等待主机完成操作…"))
                else -> Request(m, refresh, load = { it.pluginRead("plugin.list.request") }) { data ->
                    val plugins = remember(data) { data.rows("plugins") }
                    FilterTabs(PluginTab.entries.map { it.label }, tab.ordinal) { tab = PluginTab.entries[it] }
                    when {
                        tab == PluginTab.Installed -> InstalledPlugins(m, plugins, access, ask)
                        !access.manage -> Empty(I.Extension, ui("需要主机管理权限"))
                        tab == PluginTab.Browse && access.supports("pluginRegistry") ->
                            PluginDirectory(m, plugins, ask)
                        tab == PluginTab.Updates && access.supports("pluginSourceUpdates") ->
                            PluginUpdates(m, ask)
                        else -> Empty(I.Extension, ui("此主机版本不支持{0}", tab.label))
                    }
                }
            }
        }
        if (catalog && access.catalog) PluginCatalog(m) { catalog = false }
        if (source && access.installDirectory) {
            PluginInstaller(m, access, { source = false }) {
                source = false
                ask(it)
            }
        }
        pending?.let { op ->
            Confirm(ui("{0}？", op.label), ui("主机 {0} · 将影响所有客户端\n{1}", host, pluginDisplay(op.detail)), { pending = null }, op.label, dangerous = true) {
                if (busy || client == null || m.daemon !== client || !access.manage) return@Confirm
                busy = true
                scope.launch {
                    try {
                        val result = op.result(client.rpc(op.type, op.fields, timeout = 300000))
                        if (m.daemon === client) m.error = pluginDisplay(result)
                        if (op.type.endsWith(".install.request")) tab = PluginTab.Installed
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (m.daemon === client) m.error = pluginDisplay(e.message ?: ui("操作失败"))
                    } finally {
                        busy = false
                        refresh++
                    }
                }
            }
        }
    }
}

@Composable
private fun InstalledPlugins(m: PaseoModel, plugins: List<Json>, access: PluginAccess, ask: (PluginChange) -> Unit) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Json?>(null) }
    val rows = remember(plugins, query) { filterPlugins(plugins, query) }
    SearchField(query, ui("搜索已安装插件")) { query = it }
    LazyColumn(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            if (!access.manage) Hint(ui("当前连接只有读取权限"))
            else if (access.read) Request(m, load = {
                val enabled = it.rpc("get_daemon_config_request").getJSONObject("config").optBoolean("pluginsEnabled")
                json("enabled" to enabled)
            }) {
                val enabled = it.optBoolean("enabled")
                Line(I.Extension, ui("主机插件总开关"), if (enabled) "" else ui("开启后才能运行已启用的插件"), end = {
                    Toggle(ui("主机插件总开关"), enabled) { value ->
                        ask(PluginChange(
                            if (value) ui("开启主机插件") else ui("关闭主机插件"),
                            if (value) pluginTrust else ui("主机上的插件将停止运行。"),
                            "set_daemon_config_request", json("config" to json("pluginsEnabled" to value))
                        ))
                    }
                })
            }
        }
        if (rows.isEmpty()) item { Empty(I.Extension, if (query.isBlank()) ui("主机未安装插件") else ui("没有匹配的插件")) }
        items(rows) { p ->
            val status = when (p.str("status")) {
                "running" -> ui("运行中")
                "failed" -> ui("启动失败")
                else -> ui("已停用")
            }
            val version = p.obj("installation").pluginVersion()
            Panel {
                Line(I.Extension, p.str("name", p.id),
                    listOf(status, version, if (p.optBoolean("required")) ui("必需") else "", p.id)
                        .filter(String::isNotBlank).joinToString(" · ")
                ) { selected = p }
            }
        }
    }
    selected?.let { p -> PluginDetails(m, p, access, { selected = null }, ask) }
}

@Composable
private fun PluginDetails(
    m: PaseoModel, plugin: Json, access: PluginAccess, close: () -> Unit, ask: (PluginChange) -> Unit,
) {
    val id = plugin.id
    val enabled = plugin.optBoolean("enabled")
    val required = plugin.optBoolean("required")
    var logs by remember { mutableStateOf(false) }
    fun change(op: String, label: String, note: String = "") {
        val fields = json("pluginId" to id)
        if (op == "set_required") fields.put("required", !required)
        ask(PluginChange(label, "$id\n$note", "plugin.$op.request", fields))
    }
    Sheet(plugin.str("name", id), close) {
        Hint(
            pluginDisplay(listOf(id, plugin.str("description"), plugin.str("path"), plugin.str("error"))
                .filter(String::isNotBlank).joinToString("\n")),
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (access.manage) {
            Line(I.Extension, ui("启用插件"), end = {
                Toggle(ui("启用插件"), enabled) {
                    if (it) change("enable", ui("启用"), pluginTrust) else change("disable", ui("停用"))
                }
            })
            if (enabled) Line(I.Refresh, ui("重新加载")) { change("reload", ui("重新加载"), pluginTrust) }
            if (access.supports("pluginRequired") && (required || plugin.str("status") == "running")) {
                val warning = ui("必需插件启动失败将导致主机停止。")
                Line(I.Warning, ui("标为必需"), warning, end = {
                    Toggle(ui("标为必需"), required) {
                        change("set_required", if (it) ui("标为必需") else ui("取消必需"), warning)
                    }
                })
            }
            if (access.sourceStatus) PluginSourcePanel(m, id, access, ask)
            if (access.supports("pluginLogs")) {
                Line(I.Code, if (logs) ui("收起日志") else ui("查看日志")) { logs = !logs }
                if (logs) Request(m, id, load = {
                    it.pluginRead("plugin.logs.get.request", json("pluginId" to id)).also { p ->
                        check(p.str("pluginId") == id) { ui("日志与当前插件不匹配") }
                    }
                }) { data ->
                    val text = data.rows("entries").takeLast(100).joinToString("\n") {
                        "${it.str("timestamp")} ${it.str("stream")} · ${it.str("message")}"
                    }
                    SelectionContainer(Modifier.padding(horizontal = 16.dp)) {
                        Hint(pluginDisplay(text.takeLast(16000)).ifBlank { ui("暂无日志") })
                    }
                }
            }
            Line(I.DeleteOutline, ui("卸载插件")) {
                change("remove", ui("卸载"), if (plugin.pluginSourceKind !in listOf("git", "npm")) ui("保留本地目录。") else ui("将删除主机上下载的插件。"))
            }
        }
        Section(ui("设置与插件页面"), Modifier.padding(horizontal = 12.dp))
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (plugin.str("status") == "running" && access.manage) {
                if (id == "local-example") key(m.workspaceId) { PluginCounter(m, id) }
                if (access.supports("pluginSettings")) PluginSettings(m, id)
                else Hint(ui("请升级主机以使用主机设置。"))
                if (access.supports("pluginSubscriptions")) key(id) { PluginRpc(m, id) }
            } else Hint(ui("需要管理权限和正在运行的插件。"))
            Hint(ui("仅支持原生适配页面和标准主机设置。设备设置及其他 React Native 页面请在官方客户端打开。"))
        }
    }
}
