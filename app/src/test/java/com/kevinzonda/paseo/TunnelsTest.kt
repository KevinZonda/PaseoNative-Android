package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.feature.tools.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TunnelsTest {
    @Test fun capabilityAndPermissionMustBothBePresent() {
        val features = json("workspaceScriptTunnels" to true)
        val info = json("features" to features)
        assertFalse(info.supportsTunnels())
        features.put("tunnelProviders", true)
        assertTrue(info.canManageTunnels())
        info.put("permissions", JSONArray())
        assertFalse(info.supportsTunnels())
        info.put("permissions", JSONArray(listOf("daemon.read")))
        assertTrue(info.supportsTunnels())
        assertFalse(info.canManageTunnels())
        assertFalse(info.canListTunnelServices())
        info.put("permissions", JSONArray(listOf("tunnel.manage", "workspace.read")))
        assertTrue(info.supportsTunnels())
        assertTrue(info.canManageTunnels())
        assertTrue(info.canListTunnelServices())
        features.put("workspaceScriptTunnels", false)
        assertFalse(info.canListTunnelServices())
    }

    @Test fun exposureRequestsValidateTargetBeforeConfirmation() {
        for (host in listOf("localhost", "a-b.example.", "127.0.0.1", "[::1]", "::1")) {
            val request = checkNotNull(openTunnel("cloud", host, "65535"))
            assertEquals("tunnel.exposure.open.request", request.type)
            assertEquals("cloud", request.fields.getString("providerId"))
            assertEquals(host, request.fields.getString("host"))
            assertEquals(65535, request.fields.get("port"))
        }
        for (host in listOf("", "..", "-bad", "a b", "a/b", "host:90", "http://host", "me@host", "[bad]", "::1]"))
            assertNull(openTunnel("cloud", host, "80"))
        for (port in listOf("", "0", "-1", "+1", "80.5", "65536")) assertNull(openTunnel("cloud", "host", port))
        assertNull(openTunnel("", "host", "80"))
        val close = checkNotNull(closeTunnel("t-1"))
        assertEquals("tunnel.exposure.close.request", close.type)
        assertEquals("t-1", close.fields.getString("exposureId"))
    }

    @Test fun serviceTargetsUseWorkspaceAndNameInsteadOfClientPort() {
        val service = json("scriptName" to "web", "lifecycle" to "running", "port" to 3000)
        assertTrue(service.runningTunnelService())
        assertEquals("service:ws:web", service.serviceTunnelId("ws"))
        assertFalse(service.put("type", "script").runningTunnelService())
        assertFalse(service.put("type", "service").put("lifecycle", "stopped").runningTunnelService())
        val open = serviceTunnel("ws", "web", "cloud")
        assertEquals("workspace.script.tunnel.open.request", open.type)
        assertEquals("cloud", open.fields.getString("providerId"))
        assertFalse(open.fields.has("port"))
        val close = serviceTunnel("ws", "web")
        assertEquals("workspace.script.tunnel.close.request", close.type)
        assertEquals("ws", close.fields.getString("workspaceId"))
        assertEquals("web", close.fields.getString("scriptName"))
        assertFalse(close.fields.has("providerId"))
    }

    @Test fun watchBuffersEarlyEventsFiltersOtherSubscriptionsAndReleasesOnDismiss() = runBlocking {
        val events = TunnelEvents()
        val frames = mutableListOf<List<String>>()
        val released = mutableListOf<String?>()
        fun exposure(state: String) = json("id" to "one", "state" to state)
        fun update(subscription: String, state: String) =
            events.accept(json("subscriptionId" to subscription, "exposure" to exposure(state)))
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            events.watch(
                subscribe = {
                    update("old", "error")
                    update("s", "ready")
                    update("s", "closed")
                    json("subscriptionId" to "s", "exposures" to JSONArray(listOf(exposure("connecting"))))
                },
                release = { released.add(it) },
            ) { rows -> frames.add(rows.map { it.str("state") }) }
        }
        job.cancelAndJoin()
        assertEquals(listOf(listOf("connecting"), listOf("ready"), emptyList()), frames)
        assertEquals(listOf("s"), released)
    }

    @Test fun dismissDuringSubscribeStillReleasesAcquiredSubscription() = runBlocking {
        val response = CompletableDeferred<Json>()
        val released = mutableListOf<String?>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            TunnelEvents().watch({ response.await() }, { released.add(it) }) { fail("Sheet already dismissed") }
        }
        job.cancel()
        response.complete(json("subscriptionId" to "late"))
        job.join()
        assertEquals(listOf("late"), released)
    }
}
