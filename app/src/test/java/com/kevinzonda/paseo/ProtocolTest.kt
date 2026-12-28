package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.chat.Timeline
import java.util.Base64
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ProtocolTest {
    @Test
    fun direct() {
        assertEquals("ws://kevin:6767/ws", parseEndpoint("kevin").url)
        assertEquals("ws://[::1]:6767/ws", parseEndpoint("[::1]:6767").url)
        assertEquals("wss://host.local/path/ws", parseEndpoint("https://host.local/path/ws").url)
        assertEquals(
            "wss://example.org/ws",
            parseEndpoint("paseo://pair#connect=wss%3A%2F%2Fexample.org").url,
        )
    }

    @Test
    fun refuseAmbiguousHosts() {
        for (address in
            listOf(
                "ws://test@host",
                "http://host?token=abc",
                "file:///tmp",
                "foo:0",
                "",
                "relay://test:443/id?security=legacy",
            )) {
            assertTrue(address, runCatching { parseEndpoint(address) }.isFailure)
        }
    }

    private val key = ByteArray(32) { it.toByte() }.b64()
    private val route = "rt-" + "a".repeat(52)

    private fun link(v: Int, slot: String = route, mode: String = "protected"): String {
        val offer =
            json(
                "v" to v,
                "serverId" to "daemon",
                "daemonPublicKeyB64" to key,
                "minimumSecurityMode" to mode,
                "invite" to "one-time",
                "relay" to json("routeId" to slot, "endpoint" to "example.org:443"),
            )
        return "https://paseo.sh/#offer=" +
            Base64.getUrlEncoder().withoutPadding().encodeToString(offer.toString().toByteArray())
    }

    @Test
    fun routedPairing() {
        assertTrue(parseEndpoint(link(2)).url.contains("serverId=daemon&"))
        val e = parseEndpoint(link(3))
        assertTrue(e.relay)
        assertEquals("wss://example.org:443/ws?serverId=$route&role=client&v=2", e.url)
        assertEquals("daemon", e.id)
        val h = Host.create("Desktop", e)
        assertEquals("", Host.read(h.encode()).endpoint.invite)
        assertFalse(h.toString().contains(h.privateKey))
        assertFalse(e.toString().contains(key))
    }

    @Test
    fun rejectUnsupportedOffers() {
        listOf(link(3, "invalid"), link(4), link(2, mode = "unsupported")).forEach {
            assertTrue(runCatching { parseEndpoint(it) }.isFailure)
        }
    }

    private val t = Timeline()

    private fun event(
        n: Int,
        text: String,
        kind: String = "assistant_message",
        turn: String = "a",
        call: String? = null,
    ) =
        json(
            "seq" to n,
            "epoch" to "epoch",
            "event" to
                json(
                    "type" to "timeline",
                    "turnId" to turn,
                    "item" to json("type" to kind, "text" to text, "callId" to call),
                ),
        )

    private fun page(n: Int) =
        json(
            "epoch" to "epoch",
            "endCursor" to json("seq" to n),
            "startCursor" to json("seq" to n),
            "hasOlder" to (n > 1),
            "entries" to JSONArray().put(event(n, "A").obj("event").put("seqStart", n)),
        )

    @Test
    fun snapshotRace() {
        t.delta(event(1, "A"))
        t.delta(event(2, " "))
        t.delta(event(3, "B"))
        assertTrue(t.replace(page(1)))
        assertEquals("A B", t.snapshot().single().text)
        assertTrue(t.delta(event(3, "B")))
        assertEquals("A B", t.snapshot().single().text)
    }

    @Test
    fun splitTurns() {
        t.replace(page(1))
        t.delta(event(2, "new", turn = "b"))
        assertEquals(2, t.snapshot().size)
    }

    @Test
    fun toolRowsReplaceInPlace() {
        t.replace(page(1))
        t.delta(event(2, "running", "tool_call", call = "1"))
        t.delta(event(3, "next"))
        t.delta(event(4, "done", "tool_call", call = "1"))
        assertEquals(listOf("A", "done", "next"), t.snapshot().map { it.text })
    }

    @Test
    fun detectGapAndReset() {
        t.replace(page(4))
        assertFalse(t.delta(event(6, "later")))
        assertFalse(t.delta(event(5, "other").put("epoch", "changed")))
        assertFalse(t.prepend(page(1).put("staleCursor", true)))
        assertEquals(1, t.snapshot().size)
    }

    @Test
    fun pagination() {
        t.replace(page(2))
        assertNotNull(t.cursor)
        assertThrows(IllegalArgumentException::class.java) { t.prepend(page(2)) }
        assertEquals(listOf(2L), t.snapshot().map { it.seq })
        assertTrue(t.prepend(page(1)))
        assertNull(t.cursor)
        assertEquals(listOf(1L, 2L), t.snapshot().map { it.seq })
    }
}
