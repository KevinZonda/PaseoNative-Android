package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.RoutedHostClient
import com.kevinzonda.paseo.core.network.str

internal suspend fun Daemon.readHubStatus(): Json = rpc(HubRequest.STATUS).getJSONObject("status")

internal suspend fun Daemon.readHubDirectory(): Json = rpc(HubRequest.DIRECTORY).getJSONObject("directory")

internal suspend fun Daemon.applyHubChange(request: HubRequest): String =
    rpc(request.type, request.fields).str("warning")

internal suspend fun <T> Daemon.withHostChannel(
    origin: Json,
    target: Json?,
    action: suspend (RoutedHostClient) -> T,
): T = hostChannels.use(origin, target, { type, fields -> rpc(type, fields) }, action)
