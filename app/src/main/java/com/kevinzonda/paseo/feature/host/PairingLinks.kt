package com.kevinzonda.paseo.feature.host

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.parseEndpoint
import com.kevinzonda.paseo.ui
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

private const val MAX_LINK_LENGTH = 16_384

internal fun connectionParams(uri: URI, relay: Boolean): Map<String, String> {
    require(uri.host != null && uri.host.length <= 253 && '%' !in uri.rawAuthority)
    require(uri.port in 1..65535 && uri.userInfo == null && uri.fragment == null)
    val allowed =
        if (relay) setOf("key", "security", "route", "ssl", "password", "invite")
        else setOf("ssl", "password", "invite")
    val params = mutableMapOf<String, String>()
    for (entry in requireNotNull(uri.rawQuery).split('&')) {
        val name = URLDecoder.decode(entry.substringBefore('='), "UTF-8")
        val value = URLDecoder.decode(entry.substringAfter('=', ""), "UTF-8")
        require(name in allowed && name !in params)
        require(value.isNotBlank() && value.none { it.isISOControl() || it == '\uFFFD' })
        params[name] = value
    }
    require(params["ssl"] in listOf(null, "true", "false"))
    require(params["security"] in listOf(null, "protected"))
    return params
}

// Android's JSONObject accepts loose syntax and coerces numbers and booleans.
// Read only the two object levels of the v2/v3 wire schema and reject duplicate fields.
internal fun readPairingOffer(data: String): Json {
    require(data.length in 1..MAX_LINK_LENGTH)
    val payload = Base64.getUrlDecoder().decode(data).decodeToString(throwOnInvalidSequence = true)
    return JsonReader(payload.reader()).use { reader ->
        fun readFields(relay: Boolean): Json {
            val fields = Json()
            reader.beginObject()
            while (reader.hasNext()) {
                val name = reader.nextName()
                require(!fields.has(name))
                when {
                    !relay && name == "v" -> {
                        require(reader.peek() == JsonToken.NUMBER)
                        fields.put(name, reader.nextString().toInt())
                    }
                    !relay && name == "relay" -> fields.put(name, readFields(true))
                    relay && name == "useTls" -> fields.put(name, reader.nextBoolean())
                    else -> {
                        require(reader.peek() == JsonToken.STRING)
                        val value = reader.nextString()
                        require(value.isNotBlank() && value.none { it.isISOControl() })
                        fields.put(name, value)
                    }
                }
            }
            reader.endObject()
            return fields
        }
        val offer = readFields(false)
        require(reader.peek() == JsonToken.END_DOCUMENT)
        offer
    }
}

// Only accept the app's pairing routes. A general host address is valid in the manual
// form, but must never be smuggled into an externally opened #connect fragment.
internal fun parsePairingLink(raw: String): Endpoint? {
    if (raw.length !in 1..MAX_LINK_LENGTH) return null
    return try {
        val route = raw.substringBefore('#')
        require(route in listOf("paseo://pair", "paseo://pair/", "paseo:///", "paseo://"))
        val fragment = requireNotNull(URI(raw).rawFragment)
        val endpoint = when {
            fragment.startsWith("offer=") -> parseEndpoint(raw)
            fragment.startsWith("connect=") -> {
                val value = fragment.removePrefix("connect=")
                val nested = URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
                require(nested.startsWith("relay://") && '#' !in nested && nested == nested.trim())
                parseEndpoint(nested)
            }
            else -> return null
        }
        endpoint.takeIf { it.relay }
    } catch (_: Exception) {
        // URI, JSON and decoding exceptions can include the invitation or password.
        null
    }
}

/** Memory only. An incoming intent cannot replace a link while the user is reviewing it. */
internal class PairingReview {
    var pending by mutableStateOf<Endpoint?>(null)
        private set

    fun receive(raw: String): String? {
        if (pending != null) return ui("请先处理当前配对请求，再重新打开新链接")
        pending = parsePairingLink(raw) ?: return ui("配对链接无效或版本不受支持")
        return null
    }

    fun consume(reviewed: Endpoint): Boolean {
        if (pending !== reviewed) return false
        pending = null
        return true
    }
}
