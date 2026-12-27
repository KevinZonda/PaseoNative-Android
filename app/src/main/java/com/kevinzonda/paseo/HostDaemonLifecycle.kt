package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.*

internal enum class WorkerAction(private val source: String) {
    Restart("重启 Daemon"), CloseTerminals("关闭全部终端并重启"), Update("更新并重启 Daemon"),
    Stop("停止 Daemon");

    val title get() = ui(source)

    fun supported(info: Json): Boolean {
        val features = info.obj("features")
        if (!info.hostAllows("daemon.read") || !info.hostAllows("daemon.manage") ||
            !features.optBoolean("daemonStatusRpc")) return false
        return when (this) {
            Restart -> true
            Stop -> features.optBoolean("terminalsSurviveRestart") && !info.optBoolean("desktopManaged")
            CloseTerminals -> features.optBoolean("terminalsSurviveRestart")
            Update -> features.optBoolean("daemonSelfUpdate") && !info.optBoolean("desktopManaged")
        }
    }
}

internal fun replacementReady(previous: Json, current: Json, version: String?, kill: Boolean): Boolean {
    check(previous.getString("serverId") == current.getString("serverId")) { ui("重连的主机身份不匹配") }
    if (previous.getInt("pid") == current.getInt("pid")) return false
    if (version != null)
        check(version.isNotBlank() && current.str("version") == version) {
            ui("已安装，但新进程版本与预期的 {0} 不符。", version)
        }
    if (kill) {
        val pending = current.rows("terminalCleanupUnconfirmed")
        check(current.optJSONArray("terminalCleanupUnconfirmed")?.length() == 0) {
            ui("已重启，以下终端进程尚未确认关闭，请在主机上检查。\n") +
                pending.joinToString("\n") { "PID ${it.optInt("pid")} · ${it.str("role")} · ${it.str("reason")} ${it.str("detail")}" }
        }
    }
    return true
}

private suspend fun manageWorker(
    m: PaseoModel, host: Host, c: Daemon, action: WorkerAction, progress: (String) -> Unit,
): String {
    fun verify() {
        check(m.active?.uid == host.uid && m.daemon === c && !c.closed.isCompleted &&
            host.endpoint.id == m.info.str("serverId") && action.supported(m.info)) {
            ui("主机连接或权限已更改")
        }
    }
    suspend fun status(client: Daemon): Json {
        check(client.host.uid == host.uid && m.info.hostAllows("daemon.read")) { ui("无法验证主机状态") }
        val result = client.rpc("daemon.get_status.request", json("includeProviders" to false))
        check(result.str("serverId") == host.endpoint.id && result.getInt("pid") > 0) { ui("无法验证主机进程") }
        if (result.str("version").isBlank() && m.daemon === client) result.put("version", m.info.str("version"))
        return result
    }
    verify()
    val before = status(c)
    verify()
    if (action == WorkerAction.Stop) {
        val reply = c.rpc("shutdown_server_request", json("keepTerminals" to true))
        check(reply.str("status") == "shutdown_requested") { ui("主机未确认停止请求") }
        if (m.daemon === c) m.disconnect(host)
        return ui("主机已收到停止请求")
    }
    val kill = action == WorkerAction.CloseTerminals
    var version: String? = null
    if (action == WorkerAction.Update) {
        val update = c.rpc("daemon.update.request", timeout = 300_000) { phase ->
            progress(when (phase) {
                "downloading" -> ui("正在下载更新")
                "installing" -> ui("正在安装更新")
                "complete" -> ui("正在确认更新结果")
                else -> ui("正在准备更新")
            })
        }
        check(update.optBoolean("success")) { ui("主机更新失败") }
        version = update.str("newVersion")
    } else {
        val fields = json("reason" to "settings_daemon_restart_" + host.endpoint.id)
        if (kill) fields.put("killTerminals", true)
        try {
            val reply = c.rpc("restart_server_request", fields)
            check(reply.str("status") == "restart_requested") { ui("主机未确认重启请求") }
        } catch (e: IOException) {
            if (!c.closed.isCompleted && m.daemon === c) throw e
        }
    }
    progress(ui("正在等待主机新进程，关闭面板会停止检查"))
    val ready = withTimeoutOrNull(600_000) {
        while (true) {
            delay(1000)
            check(m.active?.uid == host.uid) { ui("主机已切换") }
            val next = m.daemon ?: continue
            try {
                val now = status(next)
                if (m.daemon === next && replacementReady(before, now, version, kill)) break
            } catch (e: IOException) {
                if (m.daemon === next && !next.closed.isCompleted) throw e
            }
        }
        true
    }
    check(ready == true) { ui("尚未确认新进程，请检查主机状态和日志。") }
    return if (version != null) ui("已更新到 {0} 并重启", version) else ui("Daemon 已重启")
}

@Composable
internal fun DaemonLifecycle(m: PaseoModel, host: Host) {
    val c = m.daemon
    val scope = rememberCoroutineScope()
    var pending by remember(c, m.info) { mutableStateOf<WorkerAction?>(null) }
    var running by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    Section("Daemon · " + m.info.str("version"))
    if (message.isNotBlank()) Text(message, Modifier.padding(12.dp))
    if (running) {
        BusyLine(Modifier.fillMaxWidth().padding(horizontal = 12.dp))
        return
    }
    if (c == null || !m.info.hostAllows("daemon.read")) return
    if (m.info.optBoolean("desktopManaged")) Hint(ui("此主机由桌面应用管理，请在电脑端更新。"), Modifier.padding(12.dp))
    if (!m.info.obj("features").optBoolean("daemonStatusRpc"))
        Hint(ui("主机不支持验证进程状态，无法远程重启或更新。"), Modifier.padding(12.dp))
    for (action in WorkerAction.entries.filter { it.supported(m.info) }) {
        Line(if (action == WorkerAction.Stop) I.Stop else I.Refresh, action.title, color = palette.error) {
            pending = action
        }
    }
    pending?.let { action ->
        val risk = if (action == WorkerAction.CloseTerminals || !m.info.obj("features").optBoolean("terminalsSurviveRestart"))
            ui("终端进程将被关闭，未保存的工作可能丢失。")
        else ui("终端通常会保留，请先保存工作。")
        val update = when (action) {
            WorkerAction.Update -> ui("将在远端下载并安装新版本。")
            WorkerAction.Stop -> ui("停止后可能需要在主机上手动启动 Daemon。")
            else -> ""
        }
        Confirm(action.title + "？", ui("{0} · {1}\n{2}所有设备的连接及运行中任务可能中断。{3}", host.name, host.endpoint.host, update, risk),
            { pending = null }, action.title, dangerous = true) {
            if (running) return@Confirm
            running = true
            message = ui("正在检查主机进程")
            scope.launch {
                try {
                    message = manageWorker(m, host, c, action) { text ->
                        scope.launch { if (running) message = text }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    message = e.message ?: ui("操作未确认，请检查主机状态")
                } finally {
                    running = false
                }
            }
        }
    }
}
