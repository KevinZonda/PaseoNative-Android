package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.json

internal fun Daemon.registerHostPush(token: String, events: Set<PushEvent>) {
    require(host.endpoint.protectsPushToken())
    send("register_push_token", pushRegistration(token, events))
}

internal suspend fun Daemon.unregisterHostPush(token: String, disconnecting: Boolean = false) {
    require(host.endpoint.protectsPushToken())
    val fields = json("token" to token)
    if (disconnecting) rpc("push.unregister.request", fields, timeout = 2000)
    else rpc("push.unregister.request", fields)
}
