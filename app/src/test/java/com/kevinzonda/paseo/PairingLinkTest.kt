package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.b64
import com.kevinzonda.paseo.core.network.parseEndpoint
import com.kevinzonda.paseo.feature.host.PairingReview
import com.kevinzonda.paseo.feature.host.parsePairingLink
import java.net.URLEncoder
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class PairingLinkTest {
    private val key = ByteArray(32) { it.toByte() }.b64()
    private val route = "rt-" + "a".repeat(52)
    private val payload =
        """{"v":3,"serverId":"example-123","daemonPublicKeyB64":"$key","invite":"ticket","relay":{"endpoint":"relay.example:443","routeId":"$route","useTls":true}}"""
    private val relay =
        "relay://relay.example:443/example-123?key=${encode(key)}&ssl=true&security=protected&invite=ticket"

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    private fun connect(value: String) = "paseo://pair#connect=" + encode(value)
    private fun offer(value: String = payload) =
        "paseo://pair#offer=" + Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())

    @Test
    fun supportsPairAndRootOffersAndEncodedRelay() {
        val endpoint = requireNotNull(parsePairingLink(offer()))
        assertEquals("wss://relay.example:443/ws?serverId=$route&role=client&v=2", endpoint.url)
        assertEquals("ticket", endpoint.invite)
        assertEquals("example-123", endpoint.id)
        for (path in listOf("pair/", "/", "")) {
            assertEquals(endpoint, parsePairingLink(offer().replace("//pair#", "//$path#")))
        }
        assertEquals(endpoint, parsePairingLink(connect("$relay&route=$route")))
        val v2 = requireNotNull(parsePairingLink(connect("$relay&password=a%2Bb")))
        assertEquals("a+b", v2.password)
        assertTrue("serverId=example-123" in v2.url)
        assertEquals("relay.example", v2.toString())
        assertFalse("ticket" in v2.url)
    }

    @Test
    fun rejectsUntrustedRoutesAndAmbiguousTargets() {
        val link = offer()
        listOf(
            link.replace("paseo:", "https:"),
            link.replace("pair#", "settings#"),
            link.replace("pair#", "user@pair#"),
            link.replace("pair#", "pair?token=bad#"),
            link + "&offer=other",
            link + "#connect=bad",
            link + "A".repeat(16500),
            "paseo://pair#offer=%aa",
            "paseo://pair#connect=%ZZ",
            "paseo://pair#connect=host:6767",
            connect("wss://relay.example"),
            connect("tcp://relay.example:6767?invite=ticket"),
            connect("$relay#offer=test"),
            connect("$relay&%69nvite=bad"),
            connect("$relay&unknown=abc"),
            connect(relay.replace("443", "65536")),
            connect(relay.replace("relay.example", "bad@relay.example")),
            connect(relay.replace("true", "yes")),
            connect(relay.replace("protected", "legacy")),
            connect(relay.replace("example-123", "id%2Fpath")),
        ).forEachIndexed { index, raw -> assertNull("invalid route $index", parsePairingLink(raw)) }
    }

    @Test
    fun rejectsBadOfferFieldsAndTrailingData() {
        listOf(
            payload.replace("3,", "\"3\","),
            payload.replace("3,", "3,\"v\":2,"),
            payload.replace("3,", "4,"),
            payload.replace("true", "\"false\""),
            payload.replace("example-123", "bad\\u202eid"),
            payload.replace(key, "AAAA"),
            payload.replace(route, "invalid"),
            payload.replace("relay.example:443", "relay.example:443/path"),
            payload + "{}",
            "[".repeat(4000),
        ).forEachIndexed { index, raw -> assertNull("invalid offer $index", parsePairingLink(offer(raw))) }
    }

    @Test
    fun reviewsOnceWithNoReplacementOrCredentialInErrors() {
        val review = PairingReview()
        val error = requireNotNull(review.receive(connect("$relay&invite=private")))
        assertFalse("private" in error || "ticket" in error || key in error)
        assertNull(review.pending)
        assertNull(review.receive(offer()))
        val first = requireNotNull(review.pending)
        assertNotNull(review.receive(connect(relay)))
        assertSame(first, review.pending)
        assertTrue(review.consume(first))
        assertNull(review.pending)
        assertNull(review.receive(offer()))
        assertFalse(review.consume(first))
        assertTrue(review.consume(requireNotNull(review.pending)))
    }

    @Test
    fun directInviteForPasteKeepsSecretsOutOfUrlAndDurableInviteStorage() {
        val address = "tcp://[::1]:6767?ssl=true&invite=ticket&password=p%2B1"
        val endpoint = parseEndpoint(address)
        assertEquals("wss://[::1]:6767/ws", endpoint.url)
        assertEquals("ticket", endpoint.invite)
        assertEquals("p+1", endpoint.password)
        assertFalse("ticket" in Host.create("local", endpoint).encode().toString())
        for (bad in listOf("$address&invite=other", "$address#offer=bad", address.replace("ticket", ""))) {
            assertTrue(runCatching { parseEndpoint(bad) }.isFailure)
        }
    }
}
