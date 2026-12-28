package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.host.DeviceInvite
import com.kevinzonda.paseo.feature.host.matchesConnection
import com.kevinzonda.paseo.feature.host.offeredInviteAddress
import com.kevinzonda.paseo.id
import java.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun avatarBytes(person: AccessPerson, response: Json): ByteArray {
    require(response.str("accountId") == person.id && person.avatarRevision.isNotBlank() &&
        response.str("avatarRevision") == person.avatarRevision)
    val avatar = response.obj("avatar")
    require(avatar.str("mimeType") in setOf("image/png", "image/jpeg", "image/webp", "image/gif"))
    val data = avatar.getString("data")
    require(data.length in 1..699052)
    return data.bytes64().also { require(it.size in 1..524288) }
}

internal suspend fun Daemon.readAccountAvatar(person: AccessPerson): ByteArray =
    avatarBytes(person, rpc("access.account.avatar.get.request", json("accountId" to person.id)))

internal sealed interface AccessResult {
    object Changed : AccessResult
    object Unconfirmed : AccessResult
    object Accepted : AccessResult
    class Invited(val invite: DeviceInvite) : AccessResult
}

/** Bound to one socket. Serialize reads and writes for the life of the access sheet. */
internal class DeviceAccessApi(
    private val host: Host,
    private val checkHost: (Json) -> Unit,
    private val request: suspend (String, Json, Long?) -> Json,
) {
    constructor(client: Daemon, host: Host, checkHost: (Json) -> Unit) : this(host, checkHost, { type, fields, timeout ->
        if (timeout == null) client.rpc(type, fields) else client.rpc(type, fields, timeout)
    })

    private var subscription = ""

    private suspend fun call(type: String, fields: Json = Json(), timeout: Long? = null) =
        request(type, fields, timeout)

    suspend fun read(info: Json, observe: Boolean = false): HostAccess {
        checkHost(info)
        val status = call("access.status.get.request")
        val accounts = if (observe && subscription.isEmpty() &&
            info.obj("features").optBoolean("ownedSubscriptions")
        ) {
            // Finish acquiring the subscription ID even if the sheet closes during the request.
            withContext(NonCancellable) {
                call("access.accounts.list.request", json("observe" to true), 8000)
                    .also { subscription = it.str("subscriptionId") }
            }
        } else call("access.accounts.list.request")
        currentCoroutineContext().ensureActive()
        checkHost(info)
        val parsed = hostAccess(info, status, accounts, host.publicKey)
        if (!parsed.manager || accounts.optJSONArray("invitations") != null) return parsed
        // Older directory snapshots omit invitations even for managers.
        val invites = call("access.invitation.list.request")
        checkHost(info)
        accounts.put("invitations", invites.getJSONArray("invitations"))
        return hostAccess(info, status, accounts, host.publicKey)
    }

    suspend fun release() {
        val id = subscription.takeIf { it.isNotEmpty() } ?: return
        subscription = ""
        withContext(NonCancellable) {
            runCatching { call("subscription.release.request", json("subscriptionId" to id), 3000) }
        }
    }

    suspend fun pairingAddress() = offeredInviteAddress(
        host.endpoint, call("daemon.get_pairing_offer.request", timeout = 5000),
    )

    suspend fun sessions() = call("daemon.clients.list.request", timeout = 5000).rows("sessions")

    suspend fun confirm(
        info: Json,
        previous: HostAccess,
        change: AccessChange,
        address: String?,
        workspaces: () -> List<Json>,
    ): AccessResult {
        val latest = read(info)
        if (latest.currentId != previous.currentId || latest.password != previous.password ||
            latest.protected != previous.protected || latest.relayLocked != previous.relayLocked ||
            !latest.allows(change)
        ) return AccessResult.Changed

        val target = if (change.createsInvite) checkNotNull(address) else null
        if (change.session != null) {
            checkHost(info)
            if (!change.matchesConnection(sessions(), workspaces())) return AccessResult.Changed
        }
        checkHost(info)
        val reply = call(change.op.rpc, change.fields())
        if (!change.accepted(reply)) return AccessResult.Unconfirmed
        if (target == null) return AccessResult.Accepted
        val item = reply.getJSONObject("invitation")
        return AccessResult.Invited(
            DeviceInvite(item.id, Instant.parse(item.getString("expiresAt")), target, reply.getString("token")),
        )
    }
}
