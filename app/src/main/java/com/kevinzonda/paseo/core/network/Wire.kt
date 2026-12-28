package com.kevinzonda.paseo.core.network

import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

typealias Json = JSONObject

internal fun Json.withSetting(key: String, value: Any?): Json = Json(toString()).put(key, value)

fun json(vararg fields: Pair<String, Any?>) =
    Json().apply { fields.forEach { (k, v) -> put(k, v) } }

fun Json.str(k: String, fallback: String = "") =
    if (isNull(k)) fallback else optString(k).ifBlank { fallback }

fun Json.obj(k: String) = optJSONObject(k) ?: Json()

fun Json.rows(k: String) = optJSONArray(k)?.objects().orEmpty()

fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }

fun Json.values(k: String) =
    optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

fun Json.problem(): String? =
    if (isNull("error")) null else obj("error").str("message", str("error")).ifEmpty { null }

fun uuid() = UUID.randomUUID().toString()

fun ByteArray.b64(): String = Base64.getEncoder().encodeToString(this)

fun String.bytes64(): ByteArray = Base64.getDecoder().decode(this)

private fun decode(s: String) = URLDecoder.decode(s, "UTF-8")

data class Endpoint(
    val url: String,
    val id: String = "",
    val key: String = "",
    val invite: String = "",
    val password: String = "",
    val tailscale: Boolean = false,
) {
    val relay
        get() = key.isNotEmpty()

    val host
        get() = URI(url).host.orEmpty()

    override fun toString() = host
}

fun parseEndpoint(input: String): Endpoint {
    val raw = input.trim()
    if (raw.startsWith("tcp://")) {
        val uri = URI(raw)
        val params = connectionParams(uri, relay = false)
        require(uri.path in listOf("", "/") && "invite" in params)
        val scheme = if (params["ssl"] == "true") "wss" else "ws"
        return Endpoint(
            "$scheme://${uri.rawAuthority}/ws",
            invite = params.getValue("invite"),
            password = params["password"].orEmpty(),
        )
    }
    val address =
        if (raw.contains("#connect=")) decode(raw.substringAfter("#connect=").replace("+", "%2B"))
        else raw
    if (address.contains("#offer=") || address.startsWith("relay://")) {
        val offer =
            if (address.startsWith("relay://")) {
                val u = URI(address)
                val params = connectionParams(u, relay = true)
                json(
                    "v" to if ("route" in params) 3 else 2,
                    "serverId" to u.path.removePrefix("/"),
                    "daemonPublicKeyB64" to params["key"],
                    "password" to params["password"],
                    "invite" to params["invite"],
                    "relay" to
                        json(
                            "endpoint" to u.rawAuthority,
                            "useTls" to (params["ssl"] == "true"),
                            "routeId" to params["route"],
                        ),
                )
            } else {
                readPairingOffer(address.substringAfter("#offer="))
            }
        val relay = offer.obj("relay")
        val id = offer.getString("serverId")
        val key = offer.getString("daemonPublicKeyB64")
        require(id.matches(Regex("[a-zA-Z0-9._:-]{1,256}")) && key.bytes64().size == 32)
        require(offer.str("minimumSecurityMode") in listOf("", "protected"))
        val slot =
            when (offer.getInt("v")) {
                2 -> id
                3 ->
                    relay.getString("routeId").also {
                        require(it.matches(Regex("rt-[a-z2-7]{52}")))
                    }
                else -> error(ui("不支持此配对版本"))
            }
        val protocol = if (relay.optBoolean("useTls", true)) "wss" else "ws"
        val uri = URI(protocol + "://" + relay.getString("endpoint"))
        require(
            uri.host != null && '%' !in uri.rawAuthority && uri.host.length <= 253 &&
                uri.port in 1..65535 &&
                uri.userInfo == null &&
                uri.path.isEmpty() &&
                uri.query == null &&
                uri.fragment == null
        )
        return Endpoint(
            "$uri/ws?serverId=" + URLEncoder.encode(slot, "UTF-8") + "&role=client&v=2",
            id,
            key,
            offer.str("invite"),
            offer.str("password"),
        )
    }
    val normalized = if ("://" !in address) "ws://$address" else address
    val uri = URI(normalized)
    val scheme =
        when (uri.scheme) {
            "ws",
            "http" -> "ws"
            "wss",
            "https" -> "wss"
            else -> error(ui("请使用 ws、wss 或 Paseo 配对链接"))
        }
    require(
        uri.host != null &&
            uri.userInfo == null &&
            uri.fragment == null &&
            uri.query == null &&
            uri.port in -1..65535 &&
            uri.port != 0
    ) {
        ui("主机地址无效")
    }
    val port = if (uri.port == -1 && "://" !in address) 6767 else uri.port
    val path = uri.path.takeUnless { it.isBlank() || it == "/" } ?: "/ws"
    return Endpoint(URI(scheme, null, uri.host, port, path, null, null).toString())
}

data class Host(
    val uid: String,
    val alias: String,
    val endpoint: Endpoint,
    val privateKey: String,
    val publicKey: String,
    val alternatives: List<Endpoint> = emptyList(),
    val daemonKey: String = endpoint.key,
    val hostname: String = "",
) {
    internal val routes: List<Endpoint> get() = listOf(endpoint) + alternatives

    // A relay's DNS name identifies the transport, not the paired computer.
    val name: String = alias.ifBlank {
        hostname.ifBlank {
            val direct = if (!endpoint.relay) endpoint else alternatives.firstOrNull { !it.relay }
            direct?.host.orEmpty().ifBlank { endpoint.id }
        }
    }

    override fun toString() = name

    fun encode() =
        json(
            "uid" to uid,
            "name" to name,
            "alias" to alias,
            "hostname" to hostname,
            "url" to endpoint.url,
            "id" to endpoint.id,
            "key" to endpoint.key,
            "password" to endpoint.password,
            "tailscale" to endpoint.tailscale,
            "daemonKey" to daemonKey,
            "alternatives" to org.json.JSONArray(alternatives.map {
                json("url" to it.url, "key" to it.key, "password" to it.password, "tailscale" to it.tailscale)
            }),
            "private" to privateKey,
            "public" to publicKey,
        )

    companion object {
        fun read(j: Json): Host {
            val host = Host(
                j.getString("uid"),
                if (j.has("alias")) j.str("alias") else j.str("name"),
                Endpoint(
                    j.getString("url"),
                    j.str("id"),
                    j.str("key"),
                    password = j.str("password"),
                    tailscale = j.optBoolean("tailscale"),
                ),
                j.getString("private"),
                j.getString("public"),
                j.rows("alternatives").map {
                    Endpoint(it.getString("url"), j.getString("id"), it.str("key"),
                        password = it.str("password"), tailscale = it.optBoolean("tailscale"))
                },
                j.str("daemonKey", j.str("key")),
                j.str("hostname"),
            )
            // Older builds saved the default ID/address in the same field as an alias.
            if (!j.has("alias") && (host.alias == host.endpoint.id ||
                    host.routes.any { !it.relay && it.host == host.alias }))
                return host.copy(alias = "")
            return host
        }

        fun create(name: String, endpoint: Endpoint): Host {
            val pair = com.google.crypto.tink.subtle.Ed25519Sign.KeyPair.newKeyPair()
            return Host(
                uuid(),
                name.trim(),
                endpoint,
                pair.privateKey.b64(),
                pair.publicKey.b64(),
            )
        }
    }
}
