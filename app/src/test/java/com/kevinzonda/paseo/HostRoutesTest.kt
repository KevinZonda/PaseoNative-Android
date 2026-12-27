package com.kevinzonda.paseo

import org.junit.Assert.*
import org.junit.Test

class HostRoutesTest {
    private val key = ByteArray(32) { (255 - it).toByte() }.b64()
    private val slot = "rt-" + "a".repeat(52)
    private val relay = manualRelay("relay.example:443", "desk", key, slot, true)
    private val direct = parseEndpoint("studio.local:6767").copy(id = "desk", password = "local")
    private val tail = parseEndpoint("machine.tail.ts.net").copy(tailscale = true)
    private val host = Host("uid", "Desk", direct, "private", "public")

    @Test fun oldRecordsStillLoadAndUpgradesKeepTheDeviceAndSecretsSeparate() {
        val legacy = host.encode().apply {
            remove("alternatives")
            remove("daemonKey")
            remove("tailscale")
        }
        assertEquals(host, Host.read(legacy))
        val linked = host.withRoute(relay.copy(invite = "one-time", password = "remote"))
            .authenticated("desk", key)
        val saved = Host.read(Json(linked.encode().toString()))
        assertEquals(linked, saved)
        assertEquals(host.uid, saved.uid)
        assertEquals(host.privateKey, saved.privateKey)
        assertEquals(host.publicKey, saved.publicKey)
        assertFalse(saved.encode().toString().contains("one-time"))
        assertEquals("remote", saved.endpoint.password)
        assertEquals("local", saved.alternatives.single().password)
        assertEquals(key, saved.daemonKey)
    }

    @Test fun automaticOrderIgnoresLastSuccessfulRelayButManualChoiceWinsOnce() {
        val saved = Host.read(host.withRoute(tail).withRoute(relay).encode())
        assertEquals(listOf(RouteKind.Direct, RouteKind.Tailscale, RouteKind.Relay),
            saved.dialOrder().map { it.kind })
        assertEquals(relay, saved.dialOrder(relay).first())
        val onLan = saved.withRoute(direct)
        assertEquals(3, onLan.routes.size)
        assertEquals("desk", onLan.dialOrder()[1].id)
        assertTrue(onLan.dialOrder()[1].password.isEmpty())
        assertEquals(onLan.uid, saved.uid)
    }

    @Test fun linkAndManualRelayUseTheSameValidationAndRouting() {
        assertEquals("wss://relay.example:443/ws?serverId=$slot&role=client&v=2", relay.url)
        assertEquals(key, relay.key)
        assertEquals("ws://[::1]:8080/ws?serverId=desk&role=client&v=2",
            manualRelay("[::1]:8080", "desk", key, "", false).url)
        for (bad in listOf("server", "host:0", "user@server:443", "host:443/ws", "a:443?q=x")) {
            assertThrows(Exception::class.java) { manualRelay(bad, "desk", key, "", true) }
        }
        assertThrows(Exception::class.java) { manualRelay("a:443", "desk", key, "invalid", true) }
        assertThrows(Exception::class.java) { manualRelay("a:443", "desk", "bad", "", true) }
    }

    @Test fun rejectWrongServerOrKeyEvenAfterRemovingTheRelay() {
        val pinned = host.withRoute(relay).withoutRoute(relay)
        assertThrows(Refused::class.java) { pinned.withRoute(relay.copy(id = "other")) }
        assertThrows(Refused::class.java) { pinned.withRoute(relay.copy(key = ByteArray(32).b64())) }
        assertThrows(Refused::class.java) { pinned.authenticated("other", key) }
        assertEquals("desk", pinned.withRoute(tail).endpoint.id)
    }

    @Test fun replacementAndRemovalAreScopedToOneRoute() {
        val linked = host.withRoute(relay).withRoute(tail)
        val change = linked.withRoute(parseEndpoint("new.local"), replacing = direct)
        assertFalse(change.routes.contains(direct))
        assertEquals(3, change.routes.size)
        assertThrows(IllegalStateException::class.java) { change.withRoute(relay, change.endpoint) }
        assertEquals(3, change.withRoute(relay).routes.size)
        assertEquals(change.endpoint, change.withoutRoute(relay).endpoint)
        assertEquals(RouteKind.Tailscale, change.withoutRoute(change.endpoint).endpoint.kind)
        assertThrows(IllegalArgumentException::class.java) { host.withoutRoute(direct) }
    }

    @Test fun routeFormRecognizesLinksAndClearsPasswordAcrossModes() {
        val f = RouteForm()
        f.password = "old"
        f.importLink("studio.local:6767")
        assertEquals(RouteKind.Direct, f.kind)
        assertTrue(f.password.isEmpty())
        f.change(RouteKind.Tailscale)
        f.importLink("laptop.tailnet.ts.net")
        assertTrue(f.endpoint().tailscale)
        f.importLink("relay://relay.example:443/desk?key=" +
            java.net.URLEncoder.encode(key, "UTF-8") + "&ssl=true&route=" + slot)
        assertEquals(relay, f.endpoint())
        val edit = RouteForm(host.withRoute(relay), relay)
        assertEquals(relay, edit.endpoint())
        edit.change(RouteKind.Direct)
        assertFalse(edit.retain)
    }
}
