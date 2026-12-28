package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.host.*
import org.junit.Assert.*
import org.junit.Test

class HostRoutesTest {
    private val key = ByteArray(32) { (255 - it).toByte() }.b64()
    private val slot = "rt-" + "a".repeat(52)
    private val relay = manualRelay("relay.example:443", "desk", key, slot, true)
    private val direct = parseEndpoint("studio.local:6767").copy(id = "desk", password = "local")
    private val tail = parseEndpoint("machine.tail.ts.net").copy(tailscale = true)
    private val host = Host("uid", "Desk", direct, "private", "public")

    private fun info(name: Any?) = json("serverId" to "desk", "hostname" to name)

    @Test fun displayChangesNeverMaskAChangedRouteOrCredential() {
        val linked = host.withRoute(relay)
        val renamed = linked.copy(alias = "Studio", hostname = "Work")
        assertTrue(linked.sameConnection(renamed))
        assertFalse(linked.sameSettings(renamed))
        assertTrue(linked.sameSettings(linked.copy(hostname = "Work")))
        for (changed in listOf(
            renamed.copy(uid = "other"),
            renamed.copy(privateKey = "another-key"),
            renamed.copy(publicKey = "another-key"),
            renamed.copy(daemonKey = "another-key"),
            renamed.copy(endpoint = relay.copy(id = "another-host")),
            renamed.copy(endpoint = relay.copy(invite = "ticket")),
            renamed.copy(endpoint = relay.copy(password = "new")),
            renamed.copy(alternatives = listOf(direct.copy(password = "new"))),
            renamed.withRoute(direct),
        )) {
            assertFalse(linked.sameConnection(changed))
            assertFalse(linked.sameSettings(changed.copy(alias = linked.alias)))
        }
    }

    @Test fun automaticNamesFollowTheMachineAndSurviveOfflineAndRouteChanges() {
        val paired = Host.create("  ", relay)
        assertEquals("desk", paired.name)
        val linked = paired.withRoute(direct).withRoute(relay)
        assertEquals("studio.local", linked.name)
        val online = linked.withServerInfo(info("  Work PC  "))
        assertEquals("Work PC", online.name)
        assertEquals("", RouteForm(online, relay).name)
        val offline = Host.read(Json(online.encode().toString()))
        assertEquals("Work PC", offline.name)
        assertEquals("Work PC", offline.withoutRoute(relay).name)
        assertEquals("新电脑", offline.withServerInfo(info("新电脑")).name)
    }

    @Test fun missingInvalidOrForeignMetadataCannotReplaceTheCachedName() {
        val saved = Host.create("", direct).withServerInfo(info("Work PC"))
        for (invalid in listOf(null, "  ", 42, Json(), "a\nb", "x".repeat(256)))
            assertSame(saved, saved.withServerInfo(info(invalid)))
        assertSame(saved, saved.withServerInfo(info("Other").put("serverId", "unknown")))
        assertSame(saved, saved.withServerInfo(info("Work PC")))
        assertSame(saved, saved.withServerInfo(json("serverId" to "desk")))
    }

    @Test fun explicitNamesStayExplicitEvenWhenEqualToAnAutomaticFallback() {
        for (label in listOf("My server", "desk", "studio.local", "srv_personal")) {
            val paired = Host.create(" $label ", direct).withServerInfo(info("Work PC"))
            val saved = Host.read(paired.encode()).withServerInfo(info("New PC"))
            assertEquals(label, saved.name)
            assertEquals(label, RouteForm(saved, direct).name)
            assertEquals("New PC", saved.copy(alias = "").name)
        }
    }

    @Test fun legacyDefaultsAreRecognizedByExactIdentityOrDirectAddressOnly() {
        fun legacy(name: String, endpoint: Endpoint): Host {
            val record = Host.create(name, endpoint).encode().apply {
                remove("alias")
                remove("hostname")
            }
            return Host.read(record)
        }
        val old = relay.copy(id = "srv_abc")
        val payload = info("Work PC").put("serverId", old.id)
        assertEquals("Work PC", legacy("srv_abc", old).withServerInfo(payload).name)
        assertEquals("srv_home", legacy("srv_home", old).withServerInfo(payload).name)
        assertEquals("Work PC", legacy("studio.local", direct).withServerInfo(info("Work PC")).name)
        assertEquals("Desk", legacy("Desk", direct).withServerInfo(info("Work PC")).name)
        val multi = host.withRoute(relay).encode().apply {
            remove("alias")
            put("name", "studio.local")
        }
        assertEquals("Work PC", Host.read(multi).withServerInfo(info("Work PC")).name)
    }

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
