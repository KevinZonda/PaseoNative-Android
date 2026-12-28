package com.kevinzonda.paseo.feature.provider

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.hostAllows
import com.kevinzonda.paseo.core.protocol.providerDiagnostic
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.composerReady
import com.kevinzonda.paseo.feature.host.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request

internal fun Json.providerStatusLabel() = when {
    !optBoolean("enabled", true) -> ui("已停用")
    str("status") == "ready" -> ui("可用")
    str("status") == "loading" -> ui("正在加载…")
    str("status") == "error" -> ui("加载失败")
    else -> ui("不可用")
}

internal fun Json.hasProviderIssue() =
    str("provider").isNotBlank() && optBoolean("enabled", true) &&
        (str("status") in setOf("unavailable", "error") || str("error").isNotBlank() ||
            obj("instanceSettings").requiredProviderSecret() != null)

// Only an explicit link in the snapshot identifies a sign-in service. A provider's ID,
// label and base provider are not authentication source IDs.
internal data class ProviderLoginLink(val id: String, val credentialType: String?) {
    fun resolve(sources: List<Json>): Json? = sources.singleOrNull {
        it.id == id && (credentialType == null || credentialType == it.str("credentialType"))
    }
}

internal fun Json.providerLoginLink(info: Json): ProviderLoginLink? {
    if (!info.supportsAuthentication()) return null
    val link = optJSONObject("authentication") ?: return null
    val source = link.opt("sourceId") as? String ?: return null
    val type = link.opt("credentialType") as? String
    if (source.isBlank() || link.has("credentialType") && type.isNullOrBlank()) return null
    return ProviderLoginLink(source, type)
}

@Composable
internal fun ProviderIssues(m: PaseoModel, cwd: String?) {
    val issues = m.providers.filter { it.hasProviderIssue() }
    if (issues.isEmpty()) return
    PanelSection(ui("排查提供方问题"), inset = LineInset)
    issues.forEach { entry -> key(entry.str("provider")) { ProviderHelp(m, entry, cwd) } }
}

@Composable
internal fun ProviderHelp(m: PaseoModel, entry: Json?, cwd: String?) {
    val client = m.daemon ?: return
    if (entry == null || !entry.hasProviderIssue()) return
    val id = entry.str("provider")
    key(client, id, cwd) {
        var open by remember { mutableStateOf(false) }
        val missing = entry.obj("instanceSettings").requiredProviderSecret()
        val fallback = if (missing != null) missing.str("label", missing.str("key")) + ui("（未设置）")
            else entry.providerStatusLabel()
        Line(I.Build, entry.str("label", id), entry.str("error", fallback),
            color = palette.error, unlimitedSubtitle = open) { open = !open }
        if (open) {
            fun refresh() {
                if (m.daemon === client && m.composerReady) m.loadProviders(cwd, force = true)
            }
            if (missing != null) {
                val message = if (m.info.hostAllows("daemon.manage"))
                    ui("请在「设置」的「提供方」中为此实例填写密钥。")
                else ui("请联系主机管理员为此提供方填写密钥。")
                Hint(message, Modifier.padding(horizontal = 16.dp))
            }
            ProviderActions(m, client, entry, onChanged = ::refresh)
            Line(I.Refresh, ui("重新检测"), click = ::refresh)
        }
    }
}

@Composable
internal fun ProviderActions(
    m: PaseoModel,
    client: Daemon,
    entry: Json,
    writer: AgentSettingsWriter? = null,
    onChanged: () -> Unit = {},
) {
    if (client !== m.daemon) return
    val id = entry.str("provider")
    val link = entry.providerLoginLink(m.info)
    if (link != null) key(client, m.info, link) {
        val host = remember { AuthenticationHost(m, client, m.info) }
        LaunchedEffect(host.revision) { host.observeSources() }
        val source = host.sources?.let(link::resolve)
        when {
            host.failed -> Line(I.Refresh, ui("无法读取登录服务，请检查连接和权限。")) { host.revision++ }
            host.sources == null -> Hint(ui("正在加载…"), Modifier.padding(16.dp))
            source == null -> Line(I.Refresh, ui("此登录服务暂不可用。")) { host.revision++ }
            else -> {
                val editable = host.info.canEditAuthentication() && source.loginAvailable()
                Line(I.Security, ui("服务登录与授权"), source.str("label") + "  " + source.accountSummary(),
                    unlimitedSubtitle = true, click = if (editable) ({ host.selected = source }) else null)
            }
        }
        if (host.info.canEditAuthentication()) SelectedServiceLogin(host, onChanged)
    }
    if (entry.str("signInCommand").isNotBlank()) {
        PanelSection(ui("主机登录命令"))
        SelectionContainer { Text(entry.str("signInCommand"), Modifier.padding(horizontal = 16.dp)) }
    }
    ProviderMaintenance(m, client, entry, writer)
    if (!m.info.hostAllows("daemon.read")) return
    var diagnostic by remember(client, id) { mutableStateOf(false) }
    Line(I.Info, ui("诊断信息")) { diagnostic = !diagnostic }
    if (diagnostic) Request(m, client, id, load = {
        it.providerDiagnostic(id)
    }) { result -> SelectionContainer { Text(result, Modifier.padding(16.dp)) } }
}
