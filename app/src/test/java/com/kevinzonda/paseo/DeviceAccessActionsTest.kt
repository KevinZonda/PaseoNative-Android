package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.feature.host.AccessConnection
import com.kevinzonda.paseo.feature.host.matchesConnection
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class DeviceAccessActionsTest {
    private val full = AccessGrant.Owner.permissions
    private val member = AccessGrant.Collaborator.permissions
    private fun account(id: String, permissions: List<String>) = json(
        "id" to id, "label" to id, "service" to false, "avatarRevision" to "rev",
        "permissions" to JSONArray(permissions),
    )

    private fun access(caller: String = "owner", ceiling: List<String> = full) = hostAccess(
        json("permissions" to JSONArray(ceiling)),
        json("currentAccount" to account(caller, full), "policy" to json("mode" to "protected", "relayRequiresAuth" to true)),
        json("accounts" to JSONArray(listOf(account("owner", full), account("other", member)))), "",
    )

    private fun session(account: String = "other") = json(
        "sessionId" to "live", "accountId" to account, "principalId" to account, "socketCount" to 1,
        "isCurrentSession" to false, "connectedAt" to "start", "permissions" to JSONArray(member),
    )

    @Test fun sessionWritesAreBoundToTheOriginalConnectionAndWorkspace() {
        val row = session()
        val action = AccessChange(AccessOperation.Evict, "live", session = AccessConnection.read(row))
        assertTrue(access().allows(action))
        assertFalse(access().allows(action.copy(id = "unrelated")))
        assertEquals("live", action.fields().getString("sessionId"))
        assertFalse(action.fields().has("accountId"))
        assertFalse(action.accepted(json("evicted" to 0)))
        assertTrue(action.accepted(json("evicted" to 1)))
        val workspace = json("id" to "w", "title" to "Work")
        val scope = action.copy(op = AccessOperation.Scope, workspaceId = "w", subject = "Work")
        assertTrue(scope.matchesConnection(listOf(row), listOf(workspace)))
        assertFalse(scope.matchesConnection(listOf(row), emptyList()))
        assertFalse(scope.matchesConnection(listOf(row, row), listOf(workspace)))
        assertFalse(scope.matchesConnection(listOf(session().put("connectedAt", "later")), listOf(workspace)))
        assertFalse(scope.matchesConnection(listOf(session().put("isCurrentSession", true)), listOf(workspace)))
        val result = scope.fields().put("updated", true)
        assertEquals(listOf("w"), result.obj("scope").values("workspaceIds"))
        assertTrue(scope.accepted(result))
        assertFalse(scope.accepted(result.put("sessionId", "other")))
        val clear = scope.copy(workspaceId = null)
        assertTrue(clear.fields().has("scope") && clear.fields().isNull("scope"))
        assertFalse(clear.accepted(json("updated" to true, "sessionId" to "live")))
        assertTrue(clear.accepted(clear.fields().put("updated", true)))
    }

    @Test fun delegatedAccountCannotTouchOwnerOrLiftSessionRestrictions() {
        val limited = access("delegate", member + "access.manage")
        val action = AccessChange(AccessOperation.Evict, "live", session = AccessConnection.read(session()))
        assertTrue(limited.allows(action))
        assertFalse(limited.allows(action.copy(op = AccessOperation.Scope)))
        assertFalse(limited.allows(action.copy(session = AccessConnection.read(session("owner")))))
        assertFalse(limited.allows(action.copy(session = action.session!!.copy(current = true))))
        assertFalse(access("delegate", member).allows(action))
        assertNull(AccessConnection.read(session().put("socketCount", 0)))
    }

    @Test fun onlyOwnAvatarAtTheExpectedRevisionCanChange() {
        val me = access().people.first()
        val upload = AccessChange(AccessOperation.Avatar, me.id, avatar = "AQ==", revision = "rev")
        assertTrue(access().allows(upload))
        assertFalse(access().allows(upload.copy(id = "other")))
        assertFalse(access().allows(upload.copy(revision = "stale")))
        assertFalse(access().allows(upload.copy(avatar = "x".repeat(699053))))
        assertEquals("upload", upload.fields().obj("source").str("type"))
        val reset = upload.copy(avatar = null)
        assertEquals("default", reset.fields().obj("source").str("type"))
        assertFalse(reset.accepted(json("accountId" to me.id)))
        assertTrue(reset.accepted(json("accountId" to me.id, "avatarRevision" to Json.NULL)))
        val response = json("accountId" to me.id, "avatarRevision" to "rev",
            "avatar" to json("data" to "AQ==", "mimeType" to "image/webp"))
        assertArrayEquals(byteArrayOf(1), avatarBytes(me, response))
        assertTrue(runCatching { avatarBytes(me, response.put("accountId", "other")) }.isFailure)
    }

    @Test fun externalAccountNeverReactivatesOrExceedsDelegatedPermissions() {
        val limited = access("delegate", member + "access.manage")
        val action = AccessChange(AccessOperation.External, subject = "Person", permissions = member,
            provider = "example", identity = "external-id")
        assertTrue(limited.allows(action))
        assertFalse(limited.allows(action.copy(permissions = full)))
        assertFalse(limited.allows(action.copy(identity = "x".repeat(257))))
        assertFalse(limited.allows(action.copy(provider = "")))
        assertFalse(action.fields().getBoolean("allowReactivate"))
        assertEquals("external-id", action.fields().getString("subject"))
        assertEquals("Person", action.fields().getString("label"))
        assertFalse(action.fields().has("service"))
        assertFalse(action.accepted(json("account" to account("owner", member))))
        assertTrue(action.accepted(json("account" to account("other", member))))
    }

    @Test fun rolesAndInvitesCannotBeRedirected() {
        val pair = access().people.single { it.id == "other" }.pair!!
        val role = pair.copy(op = AccessOperation.Role, permissions = full, revision = member.joinToString())
        assertTrue(access().allows(role))
        assertFalse(access().allows(role.copy(id = "owner")))
        assertFalse(access().allows(role.copy(revision = "stale")))
        assertFalse(access("delegate", member + "access.manage").allows(role))
        val invite = json("id" to "invite", "targetKind" to "existing_account", "targetAccountId" to "other")
        val reply = json("token" to "once", "invitation" to invite)
        assertTrue(pair.accepted(reply))
        invite.put("targetAccountId", "owner")
        assertFalse(pair.accepted(reply))
    }
}
