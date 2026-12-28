package com.kevinzonda.paseo.core.network

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

internal const val MAX_PAIRING_LINK_LENGTH = 16_384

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
    require(data.length in 1..MAX_PAIRING_LINK_LENGTH)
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
