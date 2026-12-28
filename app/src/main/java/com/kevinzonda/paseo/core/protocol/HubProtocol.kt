package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import java.net.URI
import org.json.JSONArray

internal fun Json.canReadHostDirectory() =
    obj("features").optBoolean("connectedHosts") && hostAllows("daemon.read")

internal fun validHubUrl(value: String): Boolean = runCatching {
    val url = URI(value.trim())
    url.scheme?.lowercase() in setOf("http", "https") && url.host != null &&
        url.rawUserInfo == null && url.rawQuery == null && url.rawFragment == null &&
        url.port in -1..65535
}.getOrDefault(false)

// The daemon has one Hub relationship. Disconnect and update don't take a target ID.
internal fun Json.sameHub(other: Json): Boolean =
    str("daemonId") == other.str("daemonId") && str("hubOrigin") == other.str("hubOrigin") &&
        str("state") == other.str("state") && values("permissions").toSet() == other.values("permissions").toSet()

internal fun Json.hubOptions(existing: Set<String>) =
    AccessGrant.Owner.permissions.filter { it in existing || hostAllows(it) }

// Avoid generating toString() with credentials from enrollment or a host connection.
internal class HubRequest private constructor(
    val type: String,
    val fields: Json,
    val sensitive: Boolean = false,
    val permission: String = "tunnel.manage",
) {
    companion object {
        const val STATUS = "hub.management.daemon.get_status.request"
        const val DIRECTORY = "hosts.list.request"

        fun connect(url: String, token: String, permissions: Set<String>): HubRequest {
            require(validHubUrl(url) && token.isNotBlank())
            return HubRequest(
                "hub.management.daemon.connect.request",
                json("hubUrl" to url.trim(), "token" to token.trim(), "permissions" to JSONArray(permissions)),
                sensitive = true,
            )
        }

        fun disconnect(force: Boolean = false) =
            HubRequest("hub.management.daemon.disconnect.request", json("force" to force))

        fun permissions(before: Set<String>, selected: Set<String>) = HubRequest(
            "hub.management.daemon.permissions.update.request",
            json("grant" to JSONArray(selected - before), "revoke" to JSONArray(before - selected)),
            permission = "access.manage",
        )

        fun add(connection: String, label: String, sourceKey: String): HubRequest {
            require(connection.trim().length in 1..16384 && label.trim().length <= 256)
            val input = json("connection" to connection.trim(), "sourceKey" to sourceKey)
            if (label.isNotBlank()) input.put("label", label.trim())
            return HubRequest("hosts.add.request", json("input" to input), sensitive = true)
        }

        private fun update(id: String, patch: Json) =
            HubRequest("hosts.update.request", json("registrationId" to id, "patch" to patch))

        fun rename(id: String, label: String): HubRequest {
            require(label.trim().length <= 256)
            return update(id, json("label" to if (label.isBlank()) Json.NULL else label.trim()))
        }

        fun enable(id: String, enabled: Boolean) = update(id, json("enabled" to enabled))

        fun remove(id: String) = HubRequest("hosts.remove.request", json("registrationId" to id))
    }
}
