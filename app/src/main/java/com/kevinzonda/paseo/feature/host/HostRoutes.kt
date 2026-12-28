package com.kevinzonda.paseo.feature.host

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.net.URI
import java.net.URLEncoder

internal enum class RouteKind {
    Relay, Direct, Tailscale;

    val label: String get() = when (this) {
        Relay -> ui("中继")
        Direct -> ui("局域网")
        Tailscale -> "Tailscale"
    }
}

internal val Endpoint.kind: RouteKind
    get() = when {
        relay -> RouteKind.Relay
        tailscale -> RouteKind.Tailscale
        else -> RouteKind.Direct
    }

internal val Endpoint.description: String
    get() = kind.label + " " + URI(url).rawAuthority

internal fun sameDaemonKey(a: String, b: String): Boolean =
    runCatching { a.bytes64().contentEquals(b.bytes64()) }.getOrDefault(false)

// Construct the same URI as the CLI and use the pairing parser for all field validation.
internal fun manualRelay(
    authority: String, serverId: String, key: String, route: String, tls: Boolean,
): Endpoint {
    val uri = URI("relay://" + authority.trim())
    require(uri.rawAuthority == authority.trim() && uri.path.isEmpty() && uri.userInfo == null)
    fun encode(value: String) = URLEncoder.encode(value.trim(), "UTF-8")
    return parseEndpoint(buildString {
        append(uri).append('/').append(encode(serverId))
        append("?key=").append(encode(key)).append("&ssl=").append(tls)
        if (route.isNotBlank()) append("&route=").append(encode(route))
    })
}

internal val Host.routes: List<Endpoint> get() = listOf(endpoint) + alternatives

// A display edit never authorizes a different pairing, route, invitation or credential.
internal fun Host.sameConnection(other: Host) =
    this === other || copy(alias = other.alias, hostname = other.hostname) == other

// A new alias is a user edit and must not be overwritten by an older pending trial.
internal fun Host.sameSettings(other: Host) = alias == other.alias && sameConnection(other)

// Older hosts can omit hostname. Keep the last known name for the same verified server.
internal fun Host.reportedHostname(info: Json): String? {
    if (endpoint.id.isBlank() || info.str("serverId") != endpoint.id) return null
    return (info.opt("hostname") as? String)?.trim()?.takeIf {
        it.isNotEmpty() && it.length <= 255 && it.none(Char::isISOControl)
    }
}

internal fun Host.withServerInfo(info: Json): Host =
    reportedHostname(info)?.takeUnless { it == hostname }?.let { copy(hostname = it) } ?: this

// The current address is for display and device invitations. New connections try direct
// paths first, even when the last successful session used the relay.
internal fun Host.dialOrder(first: Endpoint? = null): List<Endpoint> =
    routes.sortedBy {
        when {
            it == first -> -1
            it.relay -> 2
            it.tailscale -> 1
            else -> 0
        }
    }

internal fun Host.withRoute(route: Endpoint, replacing: Endpoint? = null): Host {
    val expected = endpoint.id
    if (expected.isBlank() || (route.id.isNotBlank() && route.id != expected) ||
        (daemonKey.isNotEmpty() && route.relay && !sameDaemonKey(route.key, daemonKey))
    ) throw Refused(ui("主机身份不匹配，已取消连接"))
    if (replacing != null && replacing.url != route.url && routes.any { it.url == route.url })
        error(ui("这条连接已存在，请编辑对应的连接"))
    val others = routes.filterNot { it == replacing || it.url == route.url }
    return copy(
        endpoint = route.copy(id = expected),
        alternatives = others,
        daemonKey = daemonKey.ifEmpty { route.key },
    )
}

internal fun Host.withoutRoute(route: Endpoint): Host {
    val remaining = dialOrder().filterNot { it == route }
    require(route in routes && remaining.isNotEmpty())
    val current = if (route == endpoint) remaining.first() else endpoint
    return copy(endpoint = current, alternatives = remaining - current)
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
