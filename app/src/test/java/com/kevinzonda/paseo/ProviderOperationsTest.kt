package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.ProviderUpdate
import com.kevinzonda.paseo.core.protocol.ProviderUpdateEvents
import com.kevinzonda.paseo.feature.provider.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ProviderOperationsTest {
    private fun access(vararg permissions: String, owned: Boolean = true) = ProviderAccess(
        json("permissions" to JSONArray(permissions.toList()), "features" to json(
            "providerUsageList" to true, "providerInstallation" to true, "ownedSubscriptions" to owned,
        ))
    )

    @Test fun permissionAndFeatureGates() {
        val read = access("daemon.read")
        assertTrue(read.usage && read.inspect && read.observe && read.refresh)
        assertFalse(read.manage)
        val manager = access("daemon.read", "daemon.manage")
        assertTrue(manager.manage)
        val hub = access("hub.execute")
        assertTrue(hub.refresh)
        assertFalse(hub.usage || hub.inspect || hub.manage)
        val legacy = access("daemon.read", "daemon.manage", owned = false)
        assertTrue(legacy.inspect)
        assertFalse(legacy.observe || legacy.manage)
        assertFalse(ProviderAccess(Json()).inspect)
    }

    private fun progress(id: String, text: String, status: String = "running") = json(
        "operation" to json("id" to id, "status" to status),
        "output" to JSONArray().put(json("type" to "stdout", "text" to text)),
        "subscriptionId" to "sub", "provider" to "codex",
    )

    @Test fun subscriptionIncludesImmediateProgressAndRetiresOnExit() = runBlocking {
        val stream = ProviderUpdateEvents()
        val seen = mutableListOf<String?>()
        val released = mutableListOf<String>()
        val ready = CompletableDeferred<Unit>()
        val job = launch {
            stream.observe("codex", {
                val event = "provider.installation.update.progress"
                stream.emit(event, progress("id", "ignored").put("provider", "other"))
                stream.emit(event, progress("id", "ignored").put("subscriptionId", "old"))
                stream.emit(event, progress("id", "\n"))
                stream.emit(event, progress("id", "B", "failed"))
                stream.emit("provider.installation.update.cleared",
                    json("provider" to "codex", "subscriptionId" to "sub", "operationId" to "id"))
                json("subscriptionId" to "sub", "provider" to "codex", "update" to progress("id", "A"))
            }, { released.add(it) }) {
                seen.add(it?.output)
                if (it == null) ready.complete(Unit)
            }
        }
        withTimeout(3000) { ready.await() }
        job.cancelAndJoin()
        assertEquals(listOf("A", "A\n", "A\nB", null), seen)
        assertEquals(listOf("sub"), released)
    }

    @Test fun separateRunsKeepOnlyTheirOwnOutputAndIgnoreStaleClears() {
        val prior = ProviderUpdate.apply(null, progress("a", "x".repeat(40000), "failed"))!!
        assertTrue(prior.truncated)
        assertTrue(prior.output.length < 40000)
        val next = ProviderUpdate.apply(prior, progress("b", "fresh"))!!
        assertFalse(next.truncated)
        assertEquals("fresh", next.output)
        assertSame(next, ProviderUpdate.apply(next, json("operationId" to "a")))
    }

    @Test fun inspectWaitsForVisibleRequiredSecretsOnly() {
        val settings = Json("""{"fields":[{"key":"token","type":"secret","required":true,
            "visibleWhen":{"key":"enabled","equals":true}}],"values":{},"secretStatus":{}}""")
        assertNull(settings.requiredProviderSecret())
        settings.obj("values").put("enabled", true)
        assertEquals("token", settings.requiredProviderSecret()?.str("key"))
        settings.obj("secretStatus").put("token", true)
        assertNull(settings.requiredProviderSecret())
    }

    @Test fun amountsKeepZeroAndOmitUnknownValues() {
        assertEquals("已用 0%", json("usedPct" to 0).providerAmounts())
        assertEquals("剩余 0.5 USD，上限 2 USD",
            json("remaining" to 0.5, "limit" to 2, "unit" to "usd").providerAmounts())
        assertEquals("", Json("""{"usedPct":null,"remainingPct":null}""").providerAmounts())
    }
}
