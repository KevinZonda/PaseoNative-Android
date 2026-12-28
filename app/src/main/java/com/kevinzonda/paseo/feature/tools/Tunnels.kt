package com.kevinzonda.paseo.feature.tools

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.hostAllows
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun Json.canManageTunnels() =
    obj("features").optBoolean("tunnelProviders") && hostAllows("tunnel.manage")

internal fun Json.supportsTunnels() =
    obj("features").optBoolean("tunnelProviders") && (hostAllows("tunnel.manage") || hostAllows("daemon.read"))

internal fun Json.canListTunnelServices() =
    supportsTunnels() && obj("features").optBoolean("workspaceScriptTunnels") && hostAllows("workspace.read")

private val tunnelHostLabel = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
private val tunnelIpLiteral = Regex("[0-9a-fA-F:.]+")

private fun validTunnelHost(host: String): Boolean {
    if (host.length !in 1..253) return false
    if (':' !in host) return host.removeSuffix(".").split('.').all { it.matches(tunnelHostLabel) }
    val literal = host.removeSurrounding("[", "]")
    // Parse IPv6 locally, without a DNS lookup or accepting a URL, port or user info.
    return literal.matches(tunnelIpLiteral) && "http://[$literal]/".toHttpUrlOrNull() != null
}

internal data class TunnelRequest(val type: String, val fields: Json)

internal fun openTunnel(provider: String, host: String, port: String): TunnelRequest? {
    if (provider.isBlank() || provider.length > 256 || !validTunnelHost(host)) return null
    val number = port.toIntOrNull()?.takeIf { it in 1..65535 && port.all { c -> c in '0'..'9' } } ?: return null
    return TunnelRequest(
        "tunnel.exposure.open.request",
        json("host" to host, "port" to number, "providerId" to provider),
    )
}

internal fun closeTunnel(id: String): TunnelRequest? =
    if (id.isBlank() || id.length > 256) null
    else TunnelRequest("tunnel.exposure.close.request", json("exposureId" to id))

internal fun Json.runningTunnelService() =
    str("scriptName").isNotBlank() && str("type", "service") == "service" &&
        str("lifecycle") == "running" && optInt("port") in 1..65535

internal fun serviceTunnel(workspace: String, script: String, provider: String? = null): TunnelRequest {
    require(workspace.isNotBlank() && script.isNotBlank())
    val fields = json("workspaceId" to workspace, "scriptName" to script)
    return if (provider == null) TunnelRequest("workspace.script.tunnel.close.request", fields)
    else TunnelRequest("workspace.script.tunnel.open.request", fields.put("providerId", provider))
}

// On the daemon a service exposure keeps this id across connecting, ready and closed events.
internal fun Json.serviceTunnelId(workspace: String) =
    obj("tunnel").str("exposureId", "service:$workspace:" + str("scriptName"))

internal class TunnelEvents {
    private val listeners = CopyOnWriteArraySet<Channel<Json>>()

    fun accept(payload: Json) {
        for (listener in listeners) {
            if (listener.trySend(payload).isFailure)
                listener.close(IllegalStateException(ui("隧道状态已过期，请刷新")))
        }
    }

    suspend fun watch(
        subscribe: suspend () -> Json,
        release: (String?) -> Unit,
        render: (List<Json>) -> Unit,
    ) {
        // Install the listener before requesting the snapshot, since updates can arrive
        // on the socket before the main thread resumes to consume the list response.
        val events = Channel<Json>(Channel.BUFFERED)
        listeners.add(events)
        var subscription: String? = null
        try {
            val snapshot = withContext(NonCancellable) { subscribe() }
            subscription = snapshot.str("subscriptionId").ifBlank { null }
            currentCoroutineContext().ensureActive()
            val rows = snapshot.rows("exposures").associateByTo(linkedMapOf()) { it.id }
            render(rows.values.toList())
            if (subscription == null) return
            for (event in events) {
                if (event.str("subscriptionId") != subscription) continue
                val exposure = event.obj("exposure")
                if (exposure.id.isBlank()) continue
                if (exposure.str("state") == "closed") rows.remove(exposure.id)
                else rows[exposure.id] = exposure
                render(rows.values.toList())
            }
        } finally {
            listeners.remove(events)
            events.cancel()
            release(subscription)
        }
    }
}
