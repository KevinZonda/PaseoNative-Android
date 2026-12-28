package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.ui

internal suspend fun Daemon.readDaemonStatus(serverId: String, refresh: Boolean = false): Json {
    val query = json("includeProviders" to false)
    if (refresh) query.put("forceRefresh", true)
    val result = rpc("daemon.get_status.request", query)
    check(result.str("serverId") == serverId) { ui("无法验证主机进程") }
    return result
}

internal fun passwordFields(current: String?, replacement: String?): Json {
    require(current == null || current.isNotEmpty())
    require(replacement == null || validDaemonPassword(replacement))
    return json("password" to (replacement ?: Json.NULL)).apply {
        if (current != null) put("currentPassword", current)
    }
}

internal fun validDaemonPassword(password: String) =
    password.length >= 8 && password.toByteArray().size <= 72

internal class HostPasswordResult(val configured: Boolean, val disconnectedSessions: Int)

internal suspend fun Daemon.changeHostPassword(current: String?, replacement: String?): HostPasswordResult {
    val reply = rpc("daemon.auth.password.set.request", passwordFields(current, replacement))
    return HostPasswordResult(reply.getBoolean("passwordConfigured"), reply.optInt("disconnectedSessionCount"))
}

// The host also sends log tails, PATH, local paths and third-party tool output. Only
// retain known metrics for the client and never persist or copy the raw report.
private val diagnosticMetrics = mapOf(
    "Paseo diagnostics" to setOf("Collected at", "Daemon version"),
    "Daemon process" to setOf("PID", "Node", "Uptime", "RSS", "Heap used", "External"),
    "System" to setOf("Platform", "CPU cores", "Load avg", "Memory free"),
    "Disk" to setOf("Free"),
    "Agents" to setOf("Total", "Pending permissions"),
    "Workspaces" to setOf("Projects", "Workspaces"),
    "Providers" to setOf("Total", "Available"),
)

internal fun daemonMetrics(report: String): Map<String, List<String>> {
    val groups = linkedMapOf<String, MutableList<String>>()
    var section = ""
    for (line in report.lineSequence()) {
        if (!line.startsWith("  ")) {
            if (line == "Tools" || line.startsWith("Daemon log")) break
            section = line
            continue
        }
        val label = line.drop(2).substringBefore(": ")
        if (label !in diagnosticMetrics[section].orEmpty()) continue
        val value = line.substringAfter(": ", "")
        if (value.isNotBlank() && value.length <= 96)
            groups.getOrPut(section) { mutableListOf() }.add("$label  $value")
    }
    return groups
}

internal suspend fun Daemon.readHostMetrics() = daemonMetrics(rpc("diagnostics.request").str("diagnostic"))

internal suspend fun Daemon.reloadHostConfig(): Json = rpc("daemon.config.reload.request")

internal class TailscaleChange(val status: Json, val confirmationRequired: Boolean)

internal suspend fun Daemon.changeHostTailscale(enabled: Boolean, confirmed: Boolean): TailscaleChange {
    val result = rpc("daemon.tailscale.set.request", json("enabled" to enabled, "confirmed" to confirmed))
    val confirmationRequired = result.optBoolean("confirmationRequired")
    if (confirmationRequired) check(!confirmed && !enabled)
    return TailscaleChange(result.getJSONObject("tailscale"), confirmationRequired)
}

internal suspend fun Daemon.stopHostPreservingTerminals() {
    val reply = rpc("shutdown_server_request", json("keepTerminals" to true))
    check(reply.str("status") == "shutdown_requested") { ui("主机未确认停止请求") }
}

internal suspend fun Daemon.installHostUpdate(progress: (String) -> Unit): String {
    val update = rpc("daemon.update.request", timeout = 300_000, onUpdateProgress = progress)
    check(update.optBoolean("success")) { ui("主机更新失败") }
    return update.str("newVersion")
}

internal suspend fun Daemon.requestHostRestart(serverId: String, killTerminals: Boolean) {
    val fields = json("reason" to "settings_daemon_restart_" + serverId)
    if (killTerminals) fields.put("killTerminals", true)
    val reply = rpc("restart_server_request", fields)
    check(reply.str("status") == "restart_requested") { ui("主机未确认重启请求") }
}
