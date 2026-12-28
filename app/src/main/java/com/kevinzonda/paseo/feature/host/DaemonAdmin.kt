package com.kevinzonda.paseo.feature.host

import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.hostAllows
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui

internal class DaemonAdmin(info: Json) {
    private val features = info.obj("features")
    private val read = info.hostAllows("daemon.read")
    private val manage = info.hostAllows("daemon.manage")
    val status = read && features.optBoolean("daemonStatusRpc")
    val diagnostics = read && features.optBoolean("daemonDiagnostics")
    val reload = manage && features.optBoolean("daemonConfigReload")
    val password = manage && info.hostAllows("access.manage") && features.optBoolean("daemonPasswordManagement")
    val tailscale = status && features.optBoolean("tailscale")
    val visible = tailscale || reload || password || diagnostics
    fun canToggle(state: Json) = tailscale && manage && state.str("lockedBy").isEmpty() &&
        state.str("state") in setOf("on", "waiting", "off")
}

internal fun Json.tailEnabled() = str("state") == "on" || str("state") == "waiting"

internal fun passwordFields(current: String?, replacement: String?): Json {
    require(current == null || current.isNotEmpty())
    require(replacement == null || validDaemonPassword(replacement))
    return json("password" to (replacement ?: Json.NULL)).apply {
        if (current != null) put("currentPassword", current)
    }
}

internal fun validDaemonPassword(password: String) =
    password.length >= 8 && password.toByteArray().size <= 72

private fun Host.matchesRoute(route: Endpoint) =
    route.id == endpoint.id && (!route.relay || sameDaemonKey(route.key, daemonKey))

// This capability also covers setting the first password from an unprotected session.
internal fun Host.keepsHostPassword() = alternatives.all {
    matchesRoute(it) && it.password == endpoint.password
}

// A deliberate password change applies to this saved pairing, not to another profile
// that happens to have the same host name, address, or advertised server ID.
internal fun Host.afterPasswordChange(original: Host, current: String?, replacement: String?): Host? {
    if (uid != original.uid || publicKey != original.publicKey ||
        endpoint.id.isBlank() || endpoint.id != original.endpoint.id || daemonKey != original.daemonKey
    ) return null
    fun update(route: Endpoint): Endpoint {
        if (!original.matchesRoute(route) || route !in original.routes) return route
        if (route != original.endpoint && route.password != original.endpoint.password && route.password != current)
            return route
        return route.copy(password = replacement.orEmpty())
    }
    return copy(endpoint = update(endpoint), alternatives = alternatives.map(::update))
}

internal fun PaseoModel.rememberDaemonPassword(
    original: Host, current: String?, replacement: String?, configured: Boolean,
): Boolean {
    if (configured != (replacement != null)) return false
    val saved = hosts.find { it.uid == original.uid } ?: return false
    val changed = saved.afterPasswordChange(original, current, replacement) ?: return false
    if (changed.routes.none { it.url == original.endpoint.url && it.password == replacement.orEmpty() }) return false
    val updated = hosts.map { if (it.uid == saved.uid) changed else it }
    // Update the reconnect loop even if Android Keystore is temporarily unavailable.
    connections.find { it.host.uid == original.uid }?.let { owner ->
        owner.host.afterPasswordChange(original, current, replacement)?.let {
            owner.host = it
            owner.info = Json(owner.info.toString()).put("passwordConfigured", configured)
        }
    }
    hosts = updated
    return runCatching { storage.store(updated) }.isSuccess
}

internal fun reloadSummary(reply: Json) = listOf(
    "appliedPaths" to ui("已应用"),
    "restartRequiredPaths" to ui("需要重启"),
    "overrideControlledPaths" to ui("由启动配置控制"),
).mapNotNull { (field, label) ->
    reply.values(field).takeIf { it.isNotEmpty() }?.let { label + "  " + it.joinToString(", ") }
}.joinToString("\n").ifBlank { ui("没有配置变更") }

// The host also sends log tails, PATH, local paths and third-party tool output. Only
// retain known metrics for this view and never persist or copy the raw report.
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
