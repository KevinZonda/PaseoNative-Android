package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.host.daemonMetrics
import com.kevinzonda.paseo.feature.host.passwordFields
import com.kevinzonda.paseo.feature.host.reloadSummary
import com.kevinzonda.paseo.ui

internal suspend fun Daemon.readDaemonStatus(serverId: String, refresh: Boolean = false): Json {
    val query = json("includeProviders" to false)
    if (refresh) query.put("forceRefresh", true)
    val result = rpc("daemon.get_status.request", query)
    check(result.str("serverId") == serverId) { ui("无法验证主机进程") }
    return result
}

internal class HostPasswordResult(val configured: Boolean, val disconnectedSessions: Int)

internal suspend fun Daemon.changeHostPassword(current: String?, replacement: String?): HostPasswordResult {
    val reply = rpc("daemon.auth.password.set.request", passwordFields(current, replacement))
    return HostPasswordResult(reply.getBoolean("passwordConfigured"), reply.optInt("disconnectedSessionCount"))
}

internal suspend fun Daemon.readHostMetrics() = daemonMetrics(rpc("diagnostics.request").str("diagnostic"))

internal suspend fun Daemon.reloadHostConfig() = reloadSummary(rpc("daemon.config.reload.request"))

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
