package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.*
import okio.Buffer
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class HubManualApiTest {
    private val origin = "https://hub.example"
    private val key = "sample-api-key"

    @Test fun acceptsOnlyExplicitOriginsWithTheCliLoopbackException() {
        assertEquals(origin, hubApiOrigin(" https://Hub.Example:443/ "))
        assertEquals("https://hub.example:1234", hubApiOrigin("https://hub.example:1234"))
        listOf("http://localhost:8765", "http://127.0.0.1", "http://[::1]").forEach {
            assertEquals(it, hubApiOrigin(it))
        }
        listOf(
            "http://hub.example", "http://localhost.example", "http://192.168.0.1",
            "https://hub.example/path", "https://hub.example/a/..", "https://hub.example/?x=1",
            "https://hub.example/#fragment", "https://trusted.example@other.example", "ws://localhost",
            "https://hub.example:65536", "https://hub.example\\@other.example", "",
        ).forEach {
            assertNull(it, hubApiOrigin(it))
            assertTrue(runCatching { hubApiRequest(it, key) }.isFailure)
        }
    }

    @Test fun credentialsOnlyTravelInBearerHeaderToTheSelectedHub() {
        val request = hubApiRequest(origin, key)
        assertEquals("GET", request.method)
        assertEquals("$origin/api/v1/triggers", request.url.toString())
        assertEquals("Bearer $key", request.header("Authorization"))
        assertNull(request.body)
        assertFalse(hubHttpClient.followRedirects)
        assertFalse(hubHttpClient.followSslRedirects)
        assertFalse(hubHttpClient.retryOnConnectionFailure)
        assertTrue(runCatching { hubApiRequest(origin, "x\r\nAuthorization: second") }.isFailure)
        assertFalse(validHubKey(""))
    }

    @Test fun enabledNamesExcludeDisabledTriggersAndIgnoreNewFields() {
        val triggers = listOf(
            json("name" to "triage-v2", "enabled" to true, "format" to "workflow_v2", "future" to true),
            json("name" to "disabled", "enabled" to false),
            json("name" to "malformed", "enabled" to "true"),
            json("name" to "build_2", "enabled" to true),
            json("name" to "bad trigger", "enabled" to true),
        )
        assertEquals(listOf("build_2", "triage-v2"), json("triggers" to JSONArray(triggers)).enabledHubTriggers())
        assertTrue(runCatching { Json().enabledHubTriggers() }.isFailure)
        assertFalse(validTriggerName("2bad"))
        assertFalse(validTriggerName("Build"))
    }

    @Test fun dispatchSendsRawInputsAndReusesDeliveryKeyForRetries() {
        val input = "env=staging replicas=3 ship the hotfix\n保留换行"
        val run = HubInvocation("deploy", "", input)
        repeat(2) {
            val request = hubApiRequest(origin, key, run)
            assertEquals("POST", request.method)
            assertEquals("$origin/api/v1/manual-runs", request.url.toString())
            assertEquals("Bearer $key", request.header("Authorization"))
            val buffer = Buffer()
            requireNotNull(request.body).writeTo(buffer)
            val payload = Json(buffer.readUtf8())
            assertEquals(5, payload.length())
            assertEquals(input, payload.getString("input"))
            assertEquals("default", payload.getString("projectSlug"))
            assertEquals("deploy", payload.getString("trigger"))
            assertEquals("paseo-native", payload.getString("actor"))
            assertEquals(run.deliveryKey, payload.getString("deliveryKey"))
            assertFalse(payload.toString().contains(key))
        }
        assertNotEquals(run.deliveryKey, HubInvocation("deploy", "", input).deliveryKey)
        assertEquals("example", HubInvocation("run", "example", "").body().getString("projectSlug"))
    }

    @Test fun onlyAcceptsCompleteReceiptsForTheRequestedDelivery() {
        val run = HubInvocation("deploy", "", "")
        val response = json(
            "providerEventReceiptId" to "event", "deliveryKey" to run.deliveryKey,
            "triggerRunId" to "run", "configuredTriggerName" to "deploy",
            "workflowStatus" to "future_status", "extra" to true,
        )
        assertEquals(HubReceipt("deploy", "run", "future_status"), run.receipt(response))
        response.put("deliveryKey", "different")
        assertTrue(runCatching { run.receipt(response) }.isFailure)
        response.put("deliveryKey", run.deliveryKey).remove("triggerRunId")
        assertTrue(runCatching { run.receipt(response) }.isFailure)
        response.put("triggerRunId", 42)
        assertTrue(runCatching { run.receipt(response) }.isFailure)
    }
}
