package com.kevinzonda.paseo.feature.host

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.workspace.HostDirectory
import com.kevinzonda.paseo.stamp
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private class HubAction(
    val title: String,
    val detail: String,
    val request: HubRequest,
    val dangerous: Boolean = false,
)

@Composable
internal fun HubManagement(m: PaseoModel, close: () -> Unit) {
    var manual by remember { mutableStateOf(false) }
    if (manual) {
        HubManualRun { manual = false }
        return
    }
    Sheet(ui("Hub 管理"), close) {
        val client = m.daemon
        val info = m.info
        var busy by remember(client, info.has("permissions"), info.values("permissions")) { mutableStateOf(false) }
        if (!busy) Line(I.PlayArrow, ui("运行 Hub 任务"), ui("使用 Hub API 密钥手动触发工作流")) { manual = true }
        if (client == null) {
            Hint(m.status, Modifier.padding(16.dp))
            return@Sheet
        }
        val hub = info.hostAllows("tunnel.manage")
        val directory = info.canReadHostDirectory()
        if (!hub && !directory) return@Sheet
        key(client, info.has("permissions"), info.values("permissions")) {
            var page by remember { mutableIntStateOf(if (hub) 0 else 1) }
            var notice by remember { mutableStateOf("") }
            var revision by remember { mutableIntStateOf(0) }
            val scope = rememberCoroutineScope()
            if (hub && directory) {
                FilterTabs(listOf(ui("Hub 连接"), ui("主机目录")), page, Modifier.fillMaxWidth()) {
                    if (!busy && page != it) {
                        page = it
                        notice = ""
                    }
                }
            }
            if (busy) BusyLine(Modifier.fillMaxWidth())
            else Line(I.Refresh, ui("刷新"), client.host.name) {
                notice = ""
                revision++
            }
            if (notice.isNotBlank()) Text(notice, Modifier.padding(12.dp), color = palette.error)
            val isHub = page == 0
            Request(m, revision, page, load = {
                if (isHub) it.readHubStatus()
                else it.readHubDirectory()
            }) { current ->
                var pending by remember(current) { mutableStateOf<HubAction?>(null) }
                val ask: (HubAction) -> Unit = { if (!busy) pending = it }
                if (isHub) HubRelationship(info, current, busy, ask)
                else HostDirectory(client, info, current, hub, busy, ask)
                pending?.let { action ->
                    Confirm(
                        action.title, client.host.name + "\n" + action.detail, { pending = null },
                        dangerous = action.dangerous,
                    ) {
                        if (busy) return@Confirm
                        busy = true
                        notice = ""
                        scope.launch {
                            val request = action.request
                            try {
                                if (isHub && !current.sameHub(client.readHubStatus())) {
                                    notice = ui("Hub 连接或权限已变化，请重新确认。")
                                    revision++
                                    return@launch
                                }
                                if (client !== m.daemon || !m.info.hostAllows(request.permission)) {
                                    notice = ui("连接已变化，请重新打开设置")
                                    return@launch
                                }
                                notice = client.applyHubChange(request)
                                revision++
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                notice = if (request.sensitive) ui("连接失败，请检查地址和凭据后重试。")
                                    else e.message ?: ui("操作失败")
                            } finally {
                                busy = false
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun hubState(state: String): String = when (state) {
    "connected" -> ui("已连接")
    "not_connected" -> ui("未连接")
    "connecting" -> ui("连接中")
    "reconnecting" -> ui("正在重连")
    "disconnecting" -> ui("正在断开")
    "revoked" -> ui("已撤销")
    "online" -> ui("在线")
    "offline" -> ui("离线")
    "error" -> ui("错误")
    "disabled" -> ui("已禁用")
    else -> state
}

private fun hubPermissionName(code: String) = when (code) {
    "daemon.read" -> ui("查看主机信息")
    "daemon.manage" -> ui("管理主机设置")
    "tunnel.manage" -> ui("管理隧道和主机连接")
    "access.manage" -> ui("管理访问权限")
    "workspace.read" -> ui("查看工作区")
    "workspace.write" -> ui("写入工作区")
    "workspace.manage" -> ui("管理工作区")
    "automation.manage" -> ui("管理自动化")
    "hub.execute" -> ui("通过 Hub 执行任务")
    else -> code
}

@Composable
private fun HubRelationship(info: Json, status: Json, busy: Boolean, ask: (HubAction) -> Unit) {
    val state = status.str("state")
    val origin = status.str("hubOrigin")
    val enroll = state == "not_connected" || state == "revoked"
    val active = state == "connected" || state == "reconnecting"
    val editable = enroll || (active && info.hostAllows("access.manage"))
    val initial = if (enroll) emptySet() else status.values("permissions").toSet()
    var selected by remember(status) { mutableStateOf(initial) }
    var url by remember(status) { mutableStateOf("") }
    var token by remember(status) { mutableStateOf("") }
    val details = listOf(origin, status.str("daemonId"), stamp(status.str("connectedAt")), status.str("lastError"))
    Line(I.Cloud, hubState(state), details.filter(String::isNotBlank).joinToString("\n"), unlimitedSubtitle = true)
    if (enroll) {
        Field(url, ui("Hub 地址")) { url = it }
        Spacer(Modifier.height(8.dp))
        Field(token, ui("注册令牌"), secret = true) { token = it }
        if (url.isNotBlank() && !validHubUrl(url))
            Hint(ui("请输入 HTTP 或 HTTPS 地址，去掉凭据、查询参数和片段。"), Modifier.padding(12.dp))
    }
    Section(ui("授予 Hub 的权限"))
    if (editable) {
        Panel {
            ChoiceGroup(multiple = true) {
                info.hubOptions(initial).forEach { code ->
                    ChoiceRow(hubPermissionName(code), code in selected, code, multiple = true) {
                        if (!busy) selected = if (code in selected) selected - code else selected + code
                    }
                }
            }
        }
    }
    val readOnly = if (editable) initial - info.hubOptions(initial).toSet() else initial
    if (readOnly.isNotEmpty() || !editable)
        Hint(readOnly.joinToString("\n", transform = ::hubPermissionName).ifBlank { ui("无") }, Modifier.padding(12.dp))
    if (enroll) {
        val title = ui("连接 Hub")
        Cta(title, !busy && validHubUrl(url) && token.isNotBlank()) {
            val grants = selected.joinToString("\n", transform = ::hubPermissionName).ifBlank { ui("不授予权限") }
            ask(HubAction(title, url.trim() + "\n" + grants, HubRequest.connect(url, token, selected)))
        }
    } else if (editable) {
        val title = ui("保存 Hub 权限")
        Cta(title, !busy && selected != initial) {
            val changes = (selected - initial).map { "+ " + hubPermissionName(it) } +
                (initial - selected).map { "− " + hubPermissionName(it) }
            ask(HubAction(title, origin + "\n" + changes.joinToString("\n"), HubRequest.permissions(initial, selected)))
        }
    }
    if (!busy && (active || state == "connecting")) {
        val title = ui("断开 Hub")
        Line(I.CloudOff, title, color = palette.error) {
            ask(HubAction(title, ui("断开与 {0} 的连接并请求撤销授权。", origin), HubRequest.disconnect(), true))
        }
        val force = ui("仅移除本地关联")
        Line(I.Warning, force, color = palette.error) {
            ask(HubAction(force, ui("不会通知 {0}，Hub 上的授权可能仍然有效。", origin), HubRequest.disconnect(true), true))
        }
    }
}

@Composable
private fun HostDirectory(
    client: Daemon, info: Json, directory: Json, editable: Boolean, busy: Boolean, ask: (HubAction) -> Unit,
) {
    val self = directory.obj("self")
    Hint(ui("这些连接由主机 {0} 保存。", self.str("label", self.str("serverId"))), Modifier.padding(12.dp))
    RoutedHostSessions(client, info, null)
    var adding by remember(directory) { mutableStateOf(false) }
    if (editable) {
        val add = ui("添加主机连接")
        Line(if (adding) I.Close else I.Add, if (adding) ui("取消") else add) { if (!busy) adding = !adding }
        if (adding) {
            var label by remember { mutableStateOf("") }
            var connection by remember { mutableStateOf("") }
            // The host deduplicates a retried add by (source, sourceKey).
            val sourceKey = remember(label, connection) { uuid() }
            Field(label, ui("名称（可选）")) { if (!busy && it.length <= 256) label = it }
            Spacer(Modifier.height(8.dp))
            Field(connection, ui("连接字符串"), secret = true) { if (!busy) connection = it }
            Cta(add, !busy && connection.trim().length in 1..16384) {
                val detail = ui("将连接信息保存到此主机并尝试连接。") + "\n" + label
                ask(HubAction(add, detail, HubRequest.add(connection, label, sourceKey)))
            }
        }
    }
    val hosts = directory.rows("hosts")
    if (hosts.isEmpty()) Hint(ui("尚未保存主机连接"), Modifier.padding(12.dp))
    hosts.forEach { host ->
        val id = host.str("registrationId")
        val name = host.str("label", host.str("targetDescription", id))
        val details = listOf(hubState(host.str("status")), host.str("targetDescription"), host.str("serverId"),
            host.str("version"), host.obj("error").str("message"))
        var expanded by remember(directory, id) { mutableStateOf(false) }
        Panel {
            Line(I.Computer, name, details.filter { it.isNotBlank() && it != name }.joinToString("  "),
                unlimitedSubtitle = true, end = {
                    Icon(if (expanded) I.ExpandLess else I.ExpandMore, null)
                }) { expanded = !expanded }
            if (expanded) {
                val grants = host.values("permissions").map(::hubPermissionName)
                val extra = listOf(id, host.obj("source").str("id"), stamp(host.str("connectedAt"))) + grants
                Hint(extra.filter(String::isNotBlank).joinToString("\n"), Modifier.padding(16.dp))
                RoutedHostSessions(client, info, host)
            }
            if (expanded && editable && !busy && id.isNotBlank()) {
                var label by remember(host) { mutableStateOf(host.str("label")) }
                Field(label, ui("名称（可选）")) { if (it.length <= 256) label = it }
                if (label.trim() != host.str("label")) {
                    val rename = ui("重命名")
                    Line(I.Edit, rename) {
                        val target = label.trim().ifBlank { host.str("targetDescription", id) }
                        ask(HubAction(rename, name + " → " + target, HubRequest.rename(id, label)))
                    }
                }
                val enabled = host.optBoolean("enabled")
                val title = if (enabled) ui("停用连接") else ui("启用连接")
                Line(if (enabled) I.Pause else I.PlayArrow, title) {
                    ask(HubAction(title, name, HubRequest.enable(id, !enabled), enabled))
                }
                val remove = ui("移除主机连接")
                Line(I.DeleteOutline, remove, color = palette.error) {
                    ask(HubAction(remove, ui("移除 {0} 后，需要重新提供连接信息才能恢复。", name), HubRequest.remove(id), true))
                }
            }
        }
    }
}
