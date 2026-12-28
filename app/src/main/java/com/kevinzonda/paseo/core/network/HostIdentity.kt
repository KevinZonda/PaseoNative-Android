package com.kevinzonda.paseo.core.network

import com.kevinzonda.paseo.ui

internal fun sameDaemonKey(a: String, b: String): Boolean =
    runCatching { a.bytes64().contentEquals(b.bytes64()) }.getOrDefault(false)

// Older hosts can omit hostname. Keep the last known name for the same verified server.
internal fun Host.reportedHostname(info: Json): String? {
    if (endpoint.id.isBlank() || info.str("serverId") != endpoint.id) return null
    return (info.opt("hostname") as? String)?.trim()?.takeIf {
        it.isNotEmpty() && it.length <= 255 && it.none(Char::isISOControl)
    }
}

internal fun Host.matchesRoute(route: Endpoint) =
    route.id == endpoint.id && (!route.relay || sameDaemonKey(route.key, daemonKey))

// This capability also covers setting the first password from an unprotected session.
internal fun Host.keepsHostPassword() = alternatives.all {
    matchesRoute(it) && it.password == endpoint.password
}

// Only persist a route after successful authentication. Tickets are single-use. Passwords
// belong to their own entry and must never be tried against an alternative address.
internal fun Host.authenticated(serverId: String, key: String): Host {
    if (serverId.isBlank() || (endpoint.id.isNotBlank() && endpoint.id != serverId))
        throw Refused(ui("主机身份不匹配，已取消连接"))
    if (daemonKey.isNotEmpty() && key.isNotEmpty() && !sameDaemonKey(key, daemonKey))
        throw Refused(ui("主机身份不匹配，已取消连接"))
    return copy(endpoint = endpoint.copy(id = serverId, invite = ""), daemonKey = key.ifBlank { daemonKey })
}
