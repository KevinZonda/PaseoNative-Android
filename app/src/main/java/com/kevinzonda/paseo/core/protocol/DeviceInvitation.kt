package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.parseEndpoint
import java.net.URI
import java.net.URLEncoder
import java.time.Instant

// Never forward the host password or a previous invite.
internal fun inviteAddress(endpoint: Endpoint): String? {
    val uri = URI(endpoint.url)
    val host = uri.host?.lowercase()?.trim('[', ']', '.') ?: return null
    if (uri.userInfo != null || uri.path != "/ws" || host == "localhost" ||
        host.endsWith(".localhost") || host.startsWith("127.") ||
        host in setOf("::", "::1", "0.0.0.0", "0:0:0:0:0:0:0:1", "0:0:0:0:0:0:0:0")
    ) return null
    val secure = uri.scheme == "wss"
    val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
    val authority = "${uri.host}:$port"
    if (!endpoint.relay) return "tcp://$authority?" + if (secure) "ssl=true&" else ""
    val slot = uri.query?.substringAfter("serverId=", "")?.substringBefore('&') ?: return null
    if (endpoint.id.isBlank() || slot.isBlank()) return null
    return buildString {
        append("relay://$authority/").append(URLEncoder.encode(endpoint.id, "UTF-8"))
        append("?key=").append(URLEncoder.encode(endpoint.key, "UTF-8")).append('&')
        if (slot != endpoint.id) {
            if (!slot.matches(Regex("rt-[a-z2-7]{52}"))) return null
            append("route=$slot&")
        }
        if (secure) append("ssl=true&")
    }
}

internal fun offeredInviteAddress(endpoint: Endpoint, offer: Json): String? {
    if (!offer.optBoolean("relayEnabled")) return null
    val candidate = runCatching { parseEndpoint(offer.getString("url")) }.getOrNull() ?: return null
    if (!candidate.relay || candidate.id != endpoint.id ||
        (endpoint.relay && candidate.key != endpoint.key)
    ) return null
    return inviteAddress(candidate)
}

// Not a data class. Debug output, saved state and history must not contain the link.
internal class DeviceInvite(val id: String, val expiry: Instant, address: String, token: String) {
    val link = address + "invite=" + URLEncoder.encode(token, "UTF-8")
}
