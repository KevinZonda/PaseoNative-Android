package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class DeviceAccessApiTest {
    private val host = Host("uid", "Work", parseEndpoint("work.local").copy(id = "work"), "private", "public")
    private val info = json("features" to json("ownedSubscriptions" to true))
    private val status = json(
        "currentAccount" to json(
            "id" to "owner", "service" to false, "permissions" to JSONArray(AccessGrant.Owner.permissions),
        ),
        "policy" to json("mode" to "protected", "relayRequiresAuth" to true),
    )

    private fun accounts() = json("accounts" to JSONArray(), "invitations" to JSONArray())

    @Test fun observingAccountsOwnsOneSubscriptionAndReleasesItOnce() = runBlocking {
        val observe = mutableListOf<Boolean>()
        val released = mutableListOf<String>()
        val api = DeviceAccessApi(host, { assertSame(info, it) }) { type, fields, timeout ->
            when (type) {
                "access.status.get.request" -> status
                "access.accounts.list.request" -> {
                    observe += fields.optBoolean("observe")
                    if (observe.last()) {
                        assertEquals(8000L, timeout)
                        accounts().put("subscriptionId", "mine")
                    } else accounts()
                }
                "subscription.release.request" -> {
                    assertEquals(3000L, timeout)
                    released += fields.getString("subscriptionId")
                    Json()
                }
                else -> error(type)
            }
        }
        repeat(2) { api.read(info, observe = true) }
        repeat(2) { api.release() }
        assertEquals(listOf(true, false), observe)
        assertEquals(listOf("mine"), released)
    }

    @Test fun cancellationDuringObserveStillReleasesTheAcquiredSubscription() = runBlocking {
        val requested = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<Json>()
        val released = mutableListOf<String>()
        val api = DeviceAccessApi(host, {}) { type, fields, _ ->
            when (type) {
                "access.status.get.request" -> status
                "access.accounts.list.request" -> {
                    requested.complete(Unit)
                    reply.await()
                }
                "subscription.release.request" -> {
                    released += fields.getString("subscriptionId")
                    Json()
                }
                else -> error(type)
            }
        }
        val watch = launch {
            try {
                api.read(info, observe = true)
            } finally {
                api.release()
            }
        }
        withTimeout(5000) { requested.await() }
        watch.cancel()
        reply.complete(accounts().put("subscriptionId", "pending"))
        watch.join()
        assertEquals(listOf("pending"), released)
    }

    @Test fun legacyHostFetchesSeparateInvitationsOnlyForManagers() = runBlocking {
        var invitations = 0
        val api = DeviceAccessApi(host, {}) { type, fields, _ ->
            when (type) {
                "access.status.get.request" -> status
                "access.accounts.list.request" -> {
                    assertFalse(fields.has("observe"))
                    json("accounts" to JSONArray())
                }
                "access.invitation.list.request" -> {
                    invitations++
                    json("invitations" to JSONArray())
                }
                else -> error(type)
            }
        }
        assertTrue(api.read(Json(), observe = true).manager)
        assertFalse(api.read(json("permissions" to JSONArray()), observe = true).manager)
        assertEquals(1, invitations)
    }

    @Test fun changedPolicyBlocksWritesAndWrongTargetDoesNotCountAsSuccess() = runBlocking {
        val change = AccessChange(AccessOperation.Rename, "owner", "Home")
        var writes = 0
        val api = DeviceAccessApi(host, {}) { type, fields, _ ->
            when (type) {
                "access.status.get.request" -> status
                "access.accounts.list.request" -> accounts()
                change.op.rpc -> {
                    writes++
                    assertEquals("owner", fields.getString("accountId"))
                    json("account" to json("id" to "other"))
                }
                else -> error(type)
            }
        }
        val before = api.read(info)
        status.getJSONObject("policy").put("mode", "open")
        assertSame(AccessResult.Changed, api.confirm(info, before, change, null) { emptyList() })
        assertEquals(0, writes)
        status.getJSONObject("policy").put("mode", "protected")
        assertSame(AccessResult.Unconfirmed, api.confirm(info, before, change, null) { emptyList() })
        assertEquals(1, writes)
    }
}
