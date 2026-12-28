package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class HubManagementTest {
    @Test fun validatesEnrollmentAndDoesNotGrantImplicitPermissions() {
        assertTrue(validHubUrl("http://localhost:7777"))
        listOf("hub.local", "wss://hub", "https://u:p@hub", "https://hub/?token=x",
            "https://hub/#id", "https://hub:70000", "https://").forEach {
            assertFalse(it, validHubUrl(it))
        }
        val request = HubRequest.connect(" https://hub.example/paseo/ ", " enrollment-secret ", emptySet())
        assertEquals("hub.management.daemon.connect.request", request.type)
        assertEquals("https://hub.example/paseo/", request.fields.getString("hubUrl"))
        assertEquals("enrollment-secret", request.fields.getString("token"))
        assertEquals(0, request.fields.getJSONArray("permissions").length())
        assertTrue(request.sensitive)
        assertFalse(request.toString().contains("enrollment-secret"))
        assertTrue(runCatching { HubRequest.connect("https://hub", " ", emptySet()) }.isFailure)
    }

    @Test fun onlyOffersCallerGrantsAndExistingRevocations() {
        val caller = json("permissions" to JSONArray(listOf("access.manage", "daemon.read")))
        val before = setOf("workspace.write", "daemon.read", "future.permission")
        assertEquals(setOf("access.manage", "daemon.read", "workspace.write"), caller.hubOptions(before).toSet())
        assertEquals(emptyList<String>(), json("permissions" to JSONArray()).hubOptions(emptySet()))
        assertEquals(AccessGrant.Owner.permissions, json().hubOptions(emptySet()))
        val request = HubRequest.permissions(before, before - "workspace.write" + "access.manage")
        assertEquals("access.manage", request.permission)
        assertEquals("hub.management.daemon.permissions.update.request", request.type)
        assertEquals(listOf("access.manage"), request.fields.values("grant"))
        assertEquals(listOf("workspace.write"), request.fields.values("revoke"))
    }

    @Test fun protectsAgainstRetargetingAndDefaultsToRemoteRevocation() {
        fun status() = json(
            "daemonId" to "first", "hubOrigin" to "https://hub", "state" to "connected",
            "permissions" to JSONArray(listOf("hub.execute", "daemon.read")),
        )
        assertTrue(status().sameHub(status().put("permissions", JSONArray(listOf("daemon.read", "hub.execute")))))
        assertFalse(status().sameHub(status().put("daemonId", "other")))
        assertFalse(status().sameHub(status().put("hubOrigin", "https://other")))
        assertFalse(status().sameHub(status().put("state", "revoked")))
        assertFalse(status().sameHub(status().put("permissions", JSONArray())))
        assertEquals("hub.management.daemon.disconnect.request", HubRequest.disconnect().type)
        assertFalse(HubRequest.disconnect().fields.getBoolean("force"))
        assertTrue(HubRequest.disconnect(force = true).fields.getBoolean("force"))
    }

    @Test fun hostDirectoryUsesRegistrationIdsAndNarrowPatches() {
        assertEquals("hosts.list.request", HubRequest.DIRECTORY)
        val add = HubRequest.add(" private-connection ", " ", "retry-key")
        assertEquals("hosts.add.request", add.type)
        assertTrue(add.sensitive)
        assertEquals("private-connection", add.fields.obj("input").getString("connection"))
        assertEquals("retry-key", add.fields.obj("input").getString("sourceKey"))
        assertFalse(add.fields.obj("input").has("label"))
        assertTrue(runCatching { HubRequest.add("x".repeat(16385), "label", "key") }.isFailure)
        val clear = HubRequest.rename("registration", " ").fields.obj("patch")
        assertEquals(Json.NULL, clear.get("label"))
        val update = HubRequest.enable("registration", false)
        assertEquals("hosts.update.request", update.type)
        assertEquals("registration", update.fields.getString("registrationId"))
        assertFalse(update.fields.obj("patch").getBoolean("enabled"))
        assertEquals(1, update.fields.obj("patch").length())
        val remove = HubRequest.remove("registration")
        assertEquals("hosts.remove.request", remove.type)
        assertEquals("registration", remove.fields.getString("registrationId"))
        assertEquals(1, remove.fields.length())
    }
}
