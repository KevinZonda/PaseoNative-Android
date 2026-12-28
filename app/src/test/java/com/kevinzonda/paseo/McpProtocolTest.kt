package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import java.time.Instant
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class McpProtocolTest {
    private val features = json("mcpServer" to true, "mcpServerOAuth" to true)
    private val owner = McpAccess(json("features" to features))
    private fun rights(vararg permissions: String) =
        McpAccess(json("features" to features, "permissions" to JSONArray(permissions.toList())))
    private val original = json(
        "enabled" to true,
        "publicUrl" to "https://example.com",
        "tunnel" to json("providerId" to "cloud"),
        "auth" to json("bearerTokens" to true, "defaultPermissions" to JSONArray(listOf("workspace.read"))),
    ).mcpConfig()

    @Test fun hostAndDeviceBothGateAccess() {
        assertFalse(McpAccess(Json()).supported)
        assertFalse(rights().status)
        assertTrue(rights("daemon.read").status)
        assertFalse(rights("daemon.read").manage)
        assertTrue(rights("tunnel.manage").status)
        assertTrue(rights("access.manage").manage)
        assertFalse(rights("access.manage").status)
        assertTrue(rights("access.manage").grants.isEmpty())
        assertEquals(listOf(McpGrant.Read), rights("access.manage", "daemon.read", "workspace.read").grants)
        assertEquals(3, owner.grants.size)
    }

    @Test fun reviewedConflictKeepsOnlyDeliberateLocalChanges() {
        val edited = original.copy(publicUrl = "https://edited.example", provider = "", defaults = emptyList())
        val host = original.copy(enabled = false, publicUrl = "https://changed.example", oauth = true)
        val merged = edited.rebase(original, host)
        assertEquals(edited.copy(enabled = false, oauth = true), merged)
        val patch = merged.patch(host, owner)
        assertEquals(edited.publicUrl, patch.str("publicUrl"))
        assertEquals(Json.NULL, patch.get("tunnelProviderId"))
        assertFalse(patch.has("enabled"))
        assertFalse(patch.obj("auth").has("oauth"))
        assertTrue(patch.obj("auth").has("defaultPermissions"))
        assertEquals(host, original.copy(publicUrl = original.publicUrl + " ").rebase(original, host))
    }

    @Test fun changesAreSparseAndCannotClearOtherSettings() {
        assertEquals(0, original.patch(original, owner).length())
        val changed = original.copy(enabled = false, oauth = true, provider = "", publicUrl = " ", defaults = emptyList())
        val network = changed.patch(original, rights("tunnel.manage"))
        assertFalse(network.getBoolean("enabled"))
        assertEquals(Json.NULL, network.get("tunnelProviderId"))
        assertEquals(Json.NULL, network.get("publicUrl"))
        assertFalse(network.has("auth"))
        val access = changed.patch(original, rights("access.manage"))
        assertEquals(1, access.length())
        assertTrue(access.obj("auth").getBoolean("oauth"))
        assertFalse(access.obj("auth").has("bearerTokens"))
        assertEquals(0, access.obj("auth").getJSONArray("defaultPermissions").length())
        val legacy = McpAccess(json("features" to json("mcpServer" to true)))
        assertFalse(changed.patch(original, legacy).obj("auth").has("oauth"))
        assertEquals(0, changed.patch(original, rights("daemon.read")).length())
    }

    @Test fun publicOriginMayBeClearedButCannotLeakCredentialsOrRouteTokensOverHttp() {
        listOf("", "https://a.example/", "http://localhost:8080", "http://127.0.0.1", "http://[::1]").forEach {
            assertTrue(it, validMcpOrigin(it))
        }
        listOf("https://a.example/path", "https://a.example/#x", "http://lan", "http://localhost.example",
            "https://a.example?q", "https://x:y@a.example", "not an origin").forEach {
            assertFalse(it, validMcpOrigin(it))
        }
    }

    @Test fun tokenGrantAndBrowserApprovalUseExplicitPermissions() {
        val expiry = Instant.parse("2030-01-01T00:00:00Z")
        val token = McpGrant.Orchestrate.tokenFields(" app ", expiry)
        assertEquals("app", token.str("label"))
        assertEquals(expiry.toString(), token.str("expiresAt"))
        assertEquals(listOf("daemon.read", "workspace.read", "workspace.write"), token.values("permissions"))
        assertFalse(McpGrant.Read.tokenFields("test", null).has("expiresAt"))
        assertTrue(runCatching { McpGrant.Read.tokenFields("   ", null) }.isFailure)
        val deny = mcpDecision("id", null)
        assertEquals("deny", deny.str("decision"))
        assertFalse(deny.has("permissions"))
        val allow = mcpDecision("id", McpGrant.Full)
        assertEquals("approve", allow.str("decision"))
        assertEquals("id", allow.str("approvalId"))
        assertEquals(listOf("daemon.read", "workspace.read", "workspace.write", "workspace.manage", "automation.manage"),
            allow.values("permissions"))
    }

    @Test fun filtersOtherStreamsAndSubscriptionsAndReleasesOnlyOwnedId() = runBlocking {
        val events = McpEvents()
        val snapshots = mutableListOf<String>()
        val released = mutableListOf<String>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            events.observe("status", {
                events.emit("status", json("subscriptionId" to "other", "id" to "wrong"))
                events.emit("access", json("subscriptionId" to "mine", "id" to "wrong"))
                events.emit("status", json("subscriptionId" to "mine", "id" to "early"))
                json("subscriptionId" to "mine", "id" to "initial")
            }, { released.add(it) }) { snapshots.add(it.id) }
        }
        events.emit("status", json("subscriptionId" to "mine", "id" to "late"))
        yield()
        job.cancelAndJoin()
        assertEquals(listOf("initial", "early", "late"), snapshots)
        assertEquals(listOf("mine"), released)
    }

    @Test fun dismissDuringAcquisitionStillReleasesWithoutPublishing() = runBlocking {
        val events = McpEvents()
        val response = CompletableDeferred<Json>()
        val released = mutableListOf<String>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            events.observe("access", { response.await() }, { released.add(it) }) { fail("stale access") }
        }
        job.cancel()
        response.complete(json("subscriptionId" to "mine"))
        job.join()
        assertEquals(listOf("mine"), released)
    }
}
