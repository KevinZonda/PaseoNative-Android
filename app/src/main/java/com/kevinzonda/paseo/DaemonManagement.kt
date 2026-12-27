package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class AdminChange { Reload, Enable, Disable, Disconnect }

@Composable
internal fun DaemonManagement(m: PaseoModel, close: () -> Unit) {
    val owner = m.activeSession
    val client = owner?.daemon
    val info = m.info
    Sheet(ui("主机管理"), close) {
        if (client == null) {
            Hint(m.status, Modifier.padding(16.dp))
            return@Sheet
        }
        key(client, info.has("permissions"), info.values("permissions"), info.obj("features").toString()) {
            DaemonControls(m, owner, client, info)
        }
    }
}

@Composable
private fun DaemonControls(m: PaseoModel, owner: HostSession, client: Daemon, info: Json) {
    val access = DaemonAdmin(info)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(Json()) }
    var change by remember { mutableStateOf<AdminChange?>(null) }
    var passwordDialog by remember { mutableStateOf(false) }
    var metrics by remember { mutableStateOf<Map<String, List<String>>?>(null) }
    val host = owner.host
    val tail = status.obj("tailscale")
    fun connected() = m.daemon === client && owner.daemon === client && !client.closed.isCompleted &&
        owner.info.str("serverId") == host.endpoint.id && host.endpoint.id.isNotBlank()
    fun run(task: suspend () -> Unit) {
        if (busy || !connected()) return
        busy = true
        note = ""
        scope.launch {
            try {
                check(connected())
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Do not display arbitrary host errors which could echo secrets.
                note = ui("主机操作失败，请刷新后重试")
            } finally {
                busy = false
            }
        }
    }
    suspend fun readStatus() {
        check(DaemonAdmin(m.info).status)
        val next = client.rpc("daemon.get_status.request", json("includeProviders" to false, "forceRefresh" to true))
        check(next.str("serverId") == host.endpoint.id)
        status = next
    }
    fun refresh() = run { readStatus() }
    LaunchedEffect(Unit) { if (access.status) refresh() }
    if (busy) BusyLine(Modifier.fillMaxWidth())
    Line(I.Computer, host.name, host.endpoint.host, end = {
        if (access.status && !busy) Action(I.Refresh, ui("刷新"), click = ::refresh)
    })
    if (note.isNotBlank()) Hint(note, Modifier.padding(16.dp))

    if (access.tailscale && tail.has("state")) {
        val description = when (tail.str("state")) {
            "on" -> tail.str("address", tail.str("ip", ui("已开启")))
            "waiting" -> ui("等待 Tailscale 网络")
            "off" -> ui("已关闭")
            else -> ui("主机未检测到 Tailscale")
        }
        val reason = when (tail.str("lockedBy")) {
            "main" -> ui("主监听地址已固定")
            "launch" -> ui("由启动参数控制")
            else -> ""
        }
        Line(I.Dns, "Tailscale", listOf(description, reason).filter { it.isNotBlank() }.joinToString("\n"), end = {
            if (access.canToggle(tail) && !busy) Toggle("Tailscale", tail.tailEnabled()) { enabled ->
                change = when {
                    enabled -> AdminChange.Enable
                    tail.optBoolean("disconnectsCurrentConnection") -> AdminChange.Disconnect
                    else -> AdminChange.Disable
                }
            }
        })
    }
    if (access.reload) Line(I.Sync, ui("重新加载主机配置")) {
        if (!busy) change = AdminChange.Reload
    }

    val configured = status.optBoolean("passwordConfigured", info.optBoolean("passwordConfigured"))
    val managed = status.optBoolean("passwordManagedByEnv", info.optBoolean("passwordManagedByEnv"))
    if (access.password && (status.has("passwordConfigured") || info.has("passwordConfigured"))) {
        if (managed) Line(I.Lock, ui("主机密码"), ui("由环境变量控制"))
        else {
            Line(I.Lock, if (configured) ui("更改主机密码") else ui("设置主机密码")) {
                if (!busy) passwordDialog = true
            }
            if (passwordDialog) PasswordDialog(host, configured, info.optBoolean("localCredentialAuth"),
                dismiss = { passwordDialog = false }) { current, replacement ->
                passwordDialog = false
                if (!connected() || busy || owner.host != host || !DaemonAdmin(owner.info).password) return@PasswordDialog
                busy = true
                note = ""
                // The request and local credential update must outlive the sheet.
                m.hostAction(owner) { socket ->
                    try {
                        check(socket === client)
                        val reply = socket.rpc("daemon.auth.password.set.request", passwordFields(current, replacement))
                        val now = reply.getBoolean("passwordConfigured")
                        if (m.rememberDaemonPassword(host, current, replacement, now)) {
                            status = Json(status.toString()).put("passwordConfigured", now)
                            note = ui("已更新密码，断开了 {0} 个连接", reply.optInt("disconnectedSessionCount"))
                        } else {
                            note = ui("主机密码已变更，本机未能保存，请检查连接设置")
                            m.error = note
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        note = ui("无法确认密码变更，请检查当前密码并刷新主机状态")
                    } finally {
                        busy = false
                    }
                }
            }
        }
    }
    if (access.diagnostics) {
        Line(I.BugReport, ui("主机诊断"), ui("仅显示运行指标，不保留日志与路径")) {
            run {
                metrics = null
                if (DaemonAdmin(m.info).diagnostics)
                    metrics = daemonMetrics(client.rpc("diagnostics.request").str("diagnostic"))
            }
        }
        metrics?.let { report ->
            if (report.isEmpty()) Hint(ui("暂无可显示的主机指标"), Modifier.padding(16.dp))
            report.forEach { (label, values) ->
                Line(I.BarChart, label, values.joinToString("\n"), unlimitedSubtitle = true)
            }
        }
    } else if (!access.visible) {
        Hint(ui("此设备没有所需的主机权限"), Modifier.padding(16.dp))
    }

    change?.let { operation ->
        val title = when (operation) {
            AdminChange.Reload -> ui("重新加载主机配置")
            AdminChange.Enable -> ui("开启 Tailscale 监听")
            else -> ui("关闭 Tailscale 监听")
        }
        val warning = when (operation) {
            AdminChange.Reload -> ui("将重新读取主机配置文件。认证或网络变更可能断开现有连接。")
            AdminChange.Enable -> ui("主机将允许同一 Tailscale 网络中的设备尝试连接。")
            AdminChange.Disable -> ui("使用 Tailscale 的设备可能会断开连接。")
            AdminChange.Disconnect -> ui("此操作会断开当前连接。请确认还有其他方式访问主机。")
        }
        Confirm(title, host.name + "\n" + warning, { change = null }, dangerous = true) {
            run {
                val latest = DaemonAdmin(m.info)
                if (operation == AdminChange.Reload) {
                    check(latest.reload)
                    note = reloadSummary(client.rpc("daemon.config.reload.request"))
                    if (latest.status) readStatus()
                } else {
                    check(latest.canToggle(tail))
                    val enabled = operation == AdminChange.Enable
                    val confirmed = operation == AdminChange.Disconnect
                    val result = client.rpc("daemon.tailscale.set.request",
                        json("enabled" to enabled, "confirmed" to confirmed))
                    status = Json(status.toString()).put("tailscale", result.getJSONObject("tailscale"))
                    if (result.optBoolean("confirmationRequired")) {
                        check(!confirmed && !enabled)
                        change = AdminChange.Disconnect
                    }
                }
            }
        }
    }
}

@Composable
private fun PasswordDialog(
    host: Host, configured: Boolean, localCredential: Boolean,
    dismiss: () -> Unit, submit: (String?, String?) -> Unit,
) {
    var current by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val needCurrent = configured && !localCredential
    val valid = (!needCurrent || current.isNotEmpty()) &&
        (remove || (validDaemonPassword(password) && password == repeat))
    val action = when {
        remove -> ui("移除主机密码")
        configured -> ui("更改主机密码")
        else -> ui("设置主机密码")
    }
    Dialog(dismiss, DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Panel {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Section(action)
                Hint(host.name + " · " + host.endpoint.host)
                if (host.routes.any { !it.relay && it.url.startsWith("ws://") })
                    Hint(ui("此直连地址不加密，请仅在受信任的网络中使用。"))
                if (needCurrent) Field(current, ui("当前密码"), secret = true) { current = it }
                if (!remove) {
                    Field(password, ui("新密码"), secret = true) { password = it }
                    Field(repeat, ui("再次输入新密码"), secret = true) { repeat = it }
                    Hint(ui("至少 8 个字符，最多 72 个 UTF-8 字节"))
                    if (repeat.isNotEmpty() && password != repeat) Hint(ui("两次输入的密码不一致"))
                }
                if (configured) ChoiceRow(ui("移除主机密码"), remove, multiple = true, dangerous = true) {
                    remove = !remove
                }
                Cta(action, valid) { confirm = true }
                Line(I.Close, ui("取消"), click = dismiss)
            }
        }
    }
    if (confirm) {
        val detail = if (remove) ui("移除密码可能允许未认证的连接，并会清除此设备保存的对应密码。")
            else ui("此设备会加密保存新密码，用于此主机上共用密码的连接。其他设备可能会断开连接。")
        Confirm(action, host.name + "\n" + detail, { confirm = false }, action, dangerous = true) {
            if (valid) submit(current.takeIf { needCurrent }, password.takeUnless { remove })
        }
    }
}
