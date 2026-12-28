package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.AccessChange
import com.kevinzonda.paseo.core.protocol.AccessGrant
import com.kevinzonda.paseo.core.protocol.AccessOperation
import com.kevinzonda.paseo.core.protocol.DeviceInvite
import com.kevinzonda.paseo.core.protocol.hostAccess
import com.kevinzonda.paseo.core.protocol.inviteAddress
import com.kevinzonda.paseo.core.protocol.offeredInviteAddress
import java.time.Instant
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class DeviceAccessTest {
    private val owner = AccessGrant.Owner.permissions
    private val guest = AccessGrant.Collaborator.permissions
    private val now = Instant.parse("2026-01-01T00:00:00Z")
    private fun account(id: String, permissions: List<String>) = json(
        "id" to id, "label" to id, "permissions" to JSONArray(permissions), "service" to false,
        "credentials" to JSONArray(listOf("here", "other", "revoked").map {
            json("id" to "$id-$it", "accountId" to id, "label" to it, "publicKeyB64" to "$id-$it-key",
                "revokedAt" to if (it == "revoked") "yesterday" else Json.NULL)
        }),
    )
    private val info = json("permissions" to JSONArray(owner), "currentCredentialId" to "owner-here")
    private val status = json("currentAccount" to account("owner", owner),
        "policy" to json("mode" to "protected", "relayRequiresAuth" to true))
    private val directory = json(
        "accounts" to JSONArray(listOf(account("owner", owner), account("member", guest),
            account("svc", owner).put("service", true))),
        "invitations" to JSONArray(listOf(
            json("id" to "one", "expiresAt" to now.plusSeconds(90), "targetAccountId" to "owner"),
            json("id" to "two", "expiresAt" to now.minusSeconds(10)),
            json("id" to "three", "expiresAt" to now.plusSeconds(10)),
        )),
    )
    private fun read(key: String = "owner-here-key") = hostAccess(info, status, directory, key, now)

    @Test fun ownerCanRevokeOtherCredentialsAndActiveInvitationsOnly() {
        val data = read()
        assertEquals(listOf("owner", "member"), data.people.map { it.id })
        val me = data.people.first()
        assertNull(me.remove)
        assertEquals(2, me.devices.size)
        assertNull(me.devices.first().signOut)
        val signOut = me.devices.last().signOut!!
        assertEquals("owner-other", signOut.fields().getString("credentialId"))
        assertTrue(data.allows(signOut))
        assertFalse(data.allows(signOut.copy(id = "owner-here")))
        assertFalse(signOut.accepted(json("revoked" to false, "credentialId" to signOut.id)))
        assertTrue(signOut.accepted(json("revoked" to true, "credentialId" to signOut.id)))
        assertEquals(listOf("three", "one"), data.invitations.map { it.id })
        val revoke = data.invitations.first().revoke!!
        assertEquals("three", revoke.fields().getString("invitationId"))
        assertTrue(data.allows(revoke))
        assertFalse(hostAccess(info, status, directory, "", now.plusSeconds(10)).allows(revoke))
        assertEquals("member", data.people.last().remove!!.fields().getString("accountId"))
    }

    @Test fun collaboratorSeesOnlyOwnDataAndCanSignOutAnotherDevice() {
        status.put("currentAccount", account("member", guest))
        info.remove("currentCredentialId")
        val data = read("member-here-key")
        assertFalse(data.manager)
        assertTrue(data.invitations.isEmpty() && data.policies.isEmpty() && data.grants.isEmpty())
        val me = data.people.single()
        assertNull(me.pair)
        assertNull(me.devices.first().signOut)
        assertNotNull(me.devices.last().signOut)
        assertTrue(read("").people.single().devices.all { it.signOut == null })
    }

    @Test fun delegatedManagerCannotTouchOwnerOrExceedSessionGrants() {
        status.put("currentAccount", account("delegate", owner))
        info.put("permissions", JSONArray(guest + "access.manage")).remove("currentCredentialId")
        val data = read("delegate-here-key")
        val root = data.people.single { it.id == "owner" }
        assertNull(root.remove)
        assertNull(root.pair)
        assertTrue(root.devices.all { it.signOut == null })
        assertNull(data.invitations.last().revoke)
        assertEquals(listOf(AccessGrant.Collaborator), data.grants)
        assertFalse(data.allows(AccessChange(AccessOperation.Open)))
        val pair = data.people.single { it.id == "member" }.pair!!
        assertEquals("member", pair.fields().getString("targetAccountId"))
        assertEquals("existing_account", pair.fields().str("targetKind"))
        val grant = AccessChange(AccessOperation.Invite, subject = "Alice", permissions = guest)
        assertTrue(data.allows(grant))
        assertFalse(data.allows(grant.copy(permissions = owner)))
        assertFalse(data.allows(grant.copy(subject = "x".repeat(129))))
        assertEquals("new_account", grant.fields().str("targetKind"))
        assertEquals(600_000, grant.fields().getInt("expiresInMs"))
        assertEquals(guest, grant.fields().values("targetPermissions"))
        info.put("permissions", JSONArray(guest))
        assertFalse(read().allows(pair))
        assertFalse(read().allows(grant))
    }

    @Test fun passwordAndRelayPolicyAreRespected() {
        info.put("passwordConfigured", true)
        assertTrue(read().policies.isEmpty())
        info.put("features", json("independentHostPassword" to true))
        assertEquals("open", read().policies.single().fields().str("mode"))
        status.put("policy", json("mode" to "open", "relayRequiresAuth" to false))
        assertTrue(read().grants.isEmpty())
        assertEquals("protected", read().policies.single().fields().str("mode"))
        info.put("passwordConfigured", false)
        assertTrue(read().policies.last().fields().getBoolean("relayRequiresAuth"))
    }

    @Test fun linksExcludeExistingSecretsAndPreserveTransportAndRoute() {
        val key = ByteArray(32) { 255.toByte() }.b64()
        val route = "rt-" + "a".repeat(52)
        val relay = Endpoint("wss://relay.example:443/ws?serverId=$route&role=client&v=2", "daemon", key, "old", "password")
        val invite = DeviceInvite("id", now, inviteAddress(relay)!!, "new+/")
        assertFalse(invite.link.contains("password"))
        assertFalse(invite.link.contains("old"))
        assertFalse(invite.toString().contains("invite="))
        assertEquals(relay.copy(invite = "new+/", password = ""), parseEndpoint(invite.link))
        val offer = json("relayEnabled" to true, "url" to invite.link)
        assertEquals(inviteAddress(relay), offeredInviteAddress(relay, offer))
        assertNull(offeredInviteAddress(relay.copy(id = "unrelated"), offer))
        assertNull(offeredInviteAddress(relay.copy(key = ByteArray(32).b64()), offer))
        assertNull(offeredInviteAddress(relay, offer.put("relayEnabled", false)))
        assertEquals("tcp://host.example:443?ssl=true&", inviteAddress(Endpoint("wss://host.example/ws")))
        assertNull(inviteAddress(Endpoint("ws://localhost:6767/ws")))
        assertNull(inviteAddress(Endpoint("ws://[::1]:6767/ws")))
        assertNull(inviteAddress(Endpoint("ws://host.example:6767/special")))
    }
}
