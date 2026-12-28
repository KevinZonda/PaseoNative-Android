package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.feature.provider.withSetting
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class McpApiTest {
    @Test fun changedConfigurationMustBeReviewedBeforeSubmitting() = runBlocking {
        fun status(enabled: Boolean) = json("enabled" to enabled, "auth" to json("bearerTokens" to true))
        val change = McpAction("", "", McpOperation.Configure, json("publicUrl" to Json.NULL),
            before = status(true).mcpConfig())
        val calls = mutableListOf<String>()
        val result = change.submit({ true }) { type, _ ->
            calls += type
            json("status" to status(false))
        }
        assertEquals(listOf("mcp_server.get_status.request"), calls)
        assertEquals(status(false).mcpConfig(), (result as McpResult.Conflict).current)
    }

    @Test fun expiredOrReplacedBrowserCannotReceiveApproval() = runBlocking {
        for (expired in listOf(true, false)) {
            val expires = if (expired) "2001-01-01T00:00:00Z" else "2999-01-01T00:00:00Z"
            val previous = json("id" to "a", "expiresAt" to expires, "clientName" to "browser")
            val latest = if (expired) previous else previous.withSetting("clientName", "other")
            val action = McpAction("", "", McpOperation.Decide, mcpDecision("a", McpGrant.Read),
                approval = previous)
            val result = action.submit({ true }) { type, _ ->
                assertEquals("mcp_server.access.list.request", type)
                json("approvals" to JSONArray().put(latest))
            }
            assertSame(McpResult.Expired, result)
        }
    }

    @Test fun connectionLossAfterApprovalCheckPreventsTheWrite() = runBlocking {
        val item = json("id" to "a", "expiresAt" to "2999-01-01T00:00:00Z")
        val action = McpAction("", "", McpOperation.Decide, mcpDecision("a", null), approval = item)
        var connected = true
        val result = action.submit({ connected }) { type, _ ->
            assertEquals("mcp_server.access.list.request", type)
            connected = false
            json("approvals" to JSONArray().put(item))
        }
        assertNull(result)
        assertFalse(connected)
    }

    @Test fun credentialResultIsBoundToTheIssuingConnection() = runBlocking {
        val action = McpAction("label", "", McpOperation.Token, McpGrant.Read.tokenFields("label", null))
        var connected = true
        val discarded = action.submit({ connected }) { _, _ ->
            connected = false
            json("token" to "stale")
        }
        assertNull(discarded)
        val secret = action.submit({ true }) { type, fields ->
            assertEquals("mcp_server.tokens.create.request", type)
            assertEquals("label", fields.str("label"))
            json("token" to "example")
        } as McpSecret
        assertEquals("example", secret.value)
        assertNull(secret.expires)
    }
}
