package com.kevinzonda.paseo.feature.tools

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request
import com.kevinzonda.paseo.ui.Screen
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
        // Read the current socket when an action fires, including after a confirmation.
        val current = { client != null && m.daemon === client }
        val ask: (PluginChange) -> Unit = { if (!busy && current()) pending = it }

        Screen(m, ui("插件 {0}", host), buttons = {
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
                else -> Request(client, refresh, load = { it.installedPlugins() }) { plugins ->
                    FilterTabs(PluginTab.entries.map { it.label }, tab.ordinal) { tab = PluginTab.entries[it] }
                    when {
                        tab == PluginTab.Installed -> InstalledPlugins(client, plugins, access, ask) { id ->
                            if (id == "local-example") key(m.workspaceId) { PluginCounter(client, id, current) }
                            if (access.supports("pluginSettings")) PluginSettings(client, host, id, current)
                            else Hint(ui("请升级主机以使用主机设置。"))
                            if (access.supports("pluginSubscriptions")) key(id) { PluginRpc(client, host, id, current) }
                        }
                        !access.manage -> Empty(I.Extension, ui("需要主机管理权限"))
                        tab == PluginTab.Browse && access.supports("pluginRegistry") ->
                            PluginDirectory(client, plugins, access.installSource, ask)
                        tab == PluginTab.Updates && access.supports("pluginSourceUpdates") ->
                            PluginUpdates(client, ask)
                        else -> Empty(I.Extension, ui("此主机版本不支持{0}", tab.label))
                    }
                }
            }
        }
        if (client != null && catalog && access.catalog) PluginCatalog(client) { catalog = false }
        if (client != null && source && access.installDirectory) {
            PluginInstaller(client, host, access, { source = false }, ask)
        }
        pending?.let { op ->
            Confirm(ui("{0}？", op.label), ui("将影响主机 {0} 的所有客户端\n{1}", host, redactPluginSecrets(op.detail)), { pending = null }, op.label, dangerous = true) {
                if (busy || client == null || !current() || !access.manage) return@Confirm
                source = false
                busy = true
                scope.launch {
                    try {
                        val result = client.applyPluginChange(op)
                        if (current()) m.error = redactPluginSecrets(result)
                        if (op.installs) tab = PluginTab.Installed
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (current()) m.error = redactPluginSecrets(e.message ?: ui("操作失败"))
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
private fun InstalledPlugins(
    client: Daemon, plugins: List<Json>, access: PluginAccess, ask: (PluginChange) -> Unit,
    settings: @Composable (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Json?>(null) }
    val rows = remember(plugins, query) { filterPlugins(plugins, query) }
    SearchField(query, ui("搜索已安装插件")) { query = it }
    LazyColumn(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            if (!access.manage) Hint(ui("当前连接只有读取权限"))
            else if (access.read) Request(client, load = { it.pluginSwitch() }) { enabled ->
                Line(I.Extension, ui("主机插件总开关"), if (enabled) "" else ui("开启后才能运行已启用的插件"), end = {
                    Toggle(ui("主机插件总开关"), enabled) { value ->
                        ask(pluginSwitchChange(value))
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
                        .filter(String::isNotBlank).joinToString("  ")
                ) { selected = p }
            }
        }
    }
    selected?.let { p -> PluginDetails(client, p, access, { selected = null }, ask, settings) }
}

@Composable
private fun PluginDetails(
    client: Daemon, plugin: Json, access: PluginAccess, close: () -> Unit, ask: (PluginChange) -> Unit,
    settings: @Composable (String) -> Unit,
) {
    val id = plugin.id
    val enabled = plugin.optBoolean("enabled")
    val required = plugin.optBoolean("required")
    var logs by remember { mutableStateOf(false) }
    fun change(action: PluginAction, label: String, note: String = "") {
        ask(action.change(plugin, label, note))
    }
    Sheet(plugin.str("name", id), close) {
        Hint(
            redactPluginSecrets(listOf(id, plugin.str("description"), plugin.str("path"), plugin.str("error"))
                .filter(String::isNotBlank).joinToString("\n")),
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (access.manage) {
            Line(I.Extension, ui("启用插件"), end = {
                Toggle(ui("启用插件"), enabled) {
                    if (it) change(PluginAction.Enable, ui("启用"), pluginTrust) else change(PluginAction.Disable, ui("停用"))
                }
            })
            if (enabled) Line(I.Refresh, ui("重新加载")) { change(PluginAction.Reload, ui("重新加载"), pluginTrust) }
            if (access.supports("pluginRequired") && (required || plugin.str("status") == "running")) {
                val warning = ui("必需插件启动失败将导致主机停止。")
                Line(I.Warning, ui("标为必需"), warning, end = {
                    Toggle(ui("标为必需"), required) {
                        change(PluginAction.Required, if (it) ui("标为必需") else ui("取消必需"), warning)
                    }
                })
            }
            if (access.sourceStatus) PluginSourcePanel(client, id, access, ask)
            if (access.supports("pluginLogs")) {
                Line(I.Code, if (logs) ui("收起日志") else ui("查看日志")) { logs = !logs }
                if (logs) Request(client, id, load = {
                    it.pluginLogs(id)
                }) { entries ->
                    val text = entries.joinToString("\n") {
                        "${it.str("timestamp")} ${it.str("stream")}  ${it.str("message")}"
                    }
                    SelectionContainer(Modifier.padding(horizontal = 16.dp)) {
                        Hint(redactPluginSecrets(text.takeLast(16000)).ifBlank { ui("暂无日志") })
                    }
                }
            }
            Line(I.DeleteOutline, ui("卸载插件")) {
                change(PluginAction.Remove, ui("卸载"), if (plugin.pluginSourceKind !in listOf("git", "npm")) ui("保留本地目录。") else ui("将删除主机上下载的插件。"))
            }
        }
        PanelSection(ui("设置与插件页面"))
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (plugin.str("status") == "running" && access.manage) {
                settings(id)
            } else Hint(ui("需要管理权限和正在运行的插件。"))
            Hint(ui("仅支持原生适配页面和标准主机设置。设备设置及其他 React Native 页面请在官方客户端打开。"))
        }
    }
}
