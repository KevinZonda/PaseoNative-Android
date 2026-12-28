package com.kevinzonda.paseo.feature.host

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.MAX_PAIRING_LINK_LENGTH
import com.kevinzonda.paseo.core.network.parseEndpoint
import com.kevinzonda.paseo.ui
import java.net.URI
import java.net.URLDecoder

// Only accept the app's pairing routes. A general host address is valid in the manual
// form, but must never be smuggled into an externally opened #connect fragment.
internal fun parsePairingLink(raw: String): Endpoint? {
    if (raw.length !in 1..MAX_PAIRING_LINK_LENGTH) return null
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
