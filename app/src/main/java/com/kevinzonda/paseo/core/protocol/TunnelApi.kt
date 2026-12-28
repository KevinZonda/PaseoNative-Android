package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.tools.TunnelRequest
import com.kevinzonda.paseo.feature.tools.runningTunnelService
import com.kevinzonda.paseo.ui

internal val TunnelRequest.opening get() = type.endsWith(".open.request")

internal suspend fun Daemon.tunnelProviders(timeout: Long = 30_000) =
    rpc("tunnel.providers.list.request", timeout = timeout).rows("providers")

internal suspend fun Daemon.tunnelServices(workspace: String) =
    workspaceScripts(workspace).filter { it.str("scriptName").isNotBlank() }

// A service name can point at another port after a restart. Read again at confirmation.
internal suspend fun Daemon.verifyTunnelService(workspace: String, script: String, port: String) {
    check(tunnelServices(workspace).any {
        it.runningTunnelService() && it.str("scriptName") == script &&
            it.str("port") == port && it.isNull("tunnel")
    }) { ui("服务已变化，请重新确认") }
}

internal suspend fun Daemon.observeTunnels(render: (List<Json>) -> Unit) =
    tunnelEvents.watch(
        subscribe = { rpc("tunnel.exposures.list.request", json("observe" to true), timeout = 10_000) },
        release = this::release,
        render = render,
    )

internal suspend fun Daemon.changeTunnel(request: TunnelRequest) {
    // The daemon itself allows 30 seconds for provider startup.
    rpc(request.type, request.fields, timeout = 45_000)
}
