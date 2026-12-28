package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import java.time.Instant
import org.json.JSONArray

// Keep these in sync with protocol/access.ts ACCESS_PERMISSION_PRESETS.
internal enum class AccessGrant(private val source: String, val permissions: List<String>) {
    Owner("管理者", listOf(
        "daemon.read", "daemon.manage", "tunnel.manage", "access.manage", "workspace.read",
        "workspace.write", "workspace.manage", "automation.manage", "hub.execute",
    )),
    Collaborator("协作者", listOf(
        "daemon.read", "workspace.read", "workspace.write", "workspace.manage",
        "automation.manage", "hub.execute",
    ));

    val title get() = ui(source)
}

internal enum class AccessOperation(private val source: String, val rpc: String) {
    Pair("添加设备", "access.invitation.create.request"),
    Invite("邀请成员", "access.invitation.create.request"),
    SignOut("退出设备", "access.credential.revoke.request"),
    Remove("移除账号", "access.account.revoke.request"),
    Revoke("撤销邀请", "access.invitation.revoke.request"),
    Protect("开启访问控制", "access.policy.set.request"),
    Open("关闭访问控制", "access.policy.set.request"),
    LockRelay("永久要求中继验证", "access.policy.set.request"),
    Avatar("修改头像", "access.account.avatar.set.request"),
    External("保存外部账号", "access.account.upsert_external.request"),
    Role("修改成员角色", "access.account.update.request"),
    Evict("断开连接", "access.session.evict.request"),
    Scope("替换连接范围", "access.session.set_scope.request"),
    Rename("修改我的名称", "access.account.update.request");

    val title get() = ui(source)
}

internal data class AccessConnection(
    val id: String,
    val account: String,
    val principal: String,
    val credential: String,
    val connected: String,
    val name: String,
    val transport: String,
    val permissions: Set<String>,
    val current: Boolean,
) {
    fun allowed(access: HostAccess) = access.manager && !current && account.isNotBlank() &&
        (account != "owner" || access.currentId == "owner") &&
        (principal != "owner" || access.currentId == "owner") &&
        permissions.isNotEmpty() && access.held.containsAll(permissions) &&
        access.people.any { it.id == account && it.devices.none { d -> d.current && d.id == credential } }

    companion object {
        fun read(row: Json): AccessConnection? {
            if (row.optInt("socketCount") <= 0 || row.str("sessionId").isBlank() ||
                row.str("principalId").isBlank() || row.str("connectedAt").isBlank()) return null
            return AccessConnection(
                row.str("sessionId"), row.str("accountId", row.str("principalId")), row.str("principalId"),
                row.str("credentialId"), row.str("connectedAt"), row.str("name", row.str("clientType")),
                row.str("transport"), row.values("permissions").toSet(), row.opt("isCurrentSession") != false,
            )
        }
    }
}

internal fun AccessChange.matchesConnection(sessions: List<Json>, workspaces: List<Json>): Boolean {
    val expected = session ?: return false
    val actual = sessions.singleOrNull { it.str("sessionId") == id } ?: return false
    return AccessConnection.read(actual) == expected &&
        (workspaceId == null || workspaces.singleOrNull { it.id == workspaceId }?.title == subject)
}

internal data class AccessChange(
    val op: AccessOperation,
    val id: String = "",
    val subject: String = "",
    val permissions: List<String> = emptyList(),
    val session: AccessConnection? = null,
    val workspaceId: String? = null,
    val provider: String = "",
    val identity: String = "",
    val avatar: String? = null,
    val revision: String = "",
) {
    override fun toString() = op.name
    val createsInvite get() = op == AccessOperation.Pair || op == AccessOperation.Invite

    fun fields(): Json = when (op) {
        AccessOperation.Avatar -> json("accountId" to id, "source" to
            (avatar?.let { json("type" to "upload", "data" to it) } ?: json("type" to "default")))
        AccessOperation.External -> json("provider" to provider, "subject" to identity, "label" to subject,
            "permissions" to JSONArray(permissions), "allowReactivate" to false)
        AccessOperation.Role -> json("accountId" to id, "permissions" to JSONArray(permissions))
        AccessOperation.Evict -> json("sessionId" to id)
        AccessOperation.Scope -> json("sessionId" to id, "scope" to
            (workspaceId?.let { json("workspaceIds" to JSONArray(listOf(it))) } ?: Json.NULL))
        AccessOperation.Pair -> json("targetKind" to "existing_account", "targetAccountId" to id)
        AccessOperation.Invite -> json(
            "targetKind" to "new_account", "targetLabel" to subject,
            "targetPermissions" to JSONArray(permissions),
        )
        AccessOperation.SignOut -> json("credentialId" to id)
        AccessOperation.Remove -> json("accountId" to id)
        AccessOperation.Revoke -> json("invitationId" to id)
        AccessOperation.Protect -> json("mode" to "protected")
        AccessOperation.Open -> json("mode" to "open")
        AccessOperation.LockRelay -> json("relayRequiresAuth" to true)
        AccessOperation.Rename -> json("accountId" to id, "label" to subject)
    }.apply { if (createsInvite) put("expiresInMs", 600_000) }

    fun accepted(reply: Json): Boolean = when (op) {
        AccessOperation.Avatar -> reply.str("accountId") == id && reply.has("avatarRevision") &&
            (if (avatar == null) reply.isNull("avatarRevision") else reply.str("avatarRevision").isNotBlank())
        AccessOperation.External, AccessOperation.Role -> reply.obj("account").let {
            (if (op == AccessOperation.Role) it.id == id else it.id.isNotBlank() && it.id != "owner") &&
                it.values("permissions").toSet() == permissions.toSet()
        }
        AccessOperation.Evict -> reply.optInt("evicted") > 0
        AccessOperation.Scope -> reply.str("sessionId") == id && reply.opt("updated") == true &&
            reply.has("scope") && if (workspaceId == null) reply.isNull("scope")
            else reply.obj("scope").let { it.length() == 1 && it.values("workspaceIds") == listOf(workspaceId) }
        AccessOperation.Remove, AccessOperation.SignOut, AccessOperation.Revoke -> {
            val field = fields().keys().next()
            reply.optBoolean("revoked") && reply.str(field) == id
        }
        AccessOperation.Rename -> reply.obj("account").id == id
        AccessOperation.Protect -> reply.obj("policy").str("mode") == "protected"
        AccessOperation.Open -> reply.obj("policy").str("mode") == "open"
        AccessOperation.LockRelay -> reply.obj("policy").optBoolean("relayRequiresAuth")
        AccessOperation.Pair, AccessOperation.Invite -> reply.obj("invitation").let {
            reply.str("token").isNotBlank() && it.id.isNotBlank() &&
                if (op == AccessOperation.Pair) it.str("targetKind") == "existing_account" && it.str("targetAccountId") == id
                else it.str("targetKind") == "new_account" && it.str("targetLabel") == subject &&
                    it.values("targetPermissions").toSet() == permissions.toSet()
        }
    }
}

internal data class SavedDevice(
    val id: String, val name: String, val lastUsed: String,
    val current: Boolean, val signOut: AccessChange?,
)

internal data class AccessPerson(
    val id: String, val name: String, val role: String, val devices: List<SavedDevice>,
    val pair: AccessChange?, val remove: AccessChange?,
    val avatarRevision: String = "",
)

internal data class PendingInvite(
    val id: String, val name: String, val expiresAt: Instant, val revoke: AccessChange?,
)

internal data class HostAccess(
    val currentId: String,
    val manager: Boolean,
    val protected: Boolean,
    val relayLocked: Boolean,
    val password: Boolean,
    val people: List<AccessPerson>,
    val invitations: List<PendingInvite>,
    val grants: List<AccessGrant>,
    val policies: List<AccessChange>,
    val held: Set<String>,
) {
    // Confirm against a fresh read as well as the rendered snapshot. Do not trust stale row IDs.
    fun allows(change: AccessChange): Boolean = when (change.op) {
        AccessOperation.Avatar -> change.id == currentId && people.any {
            it.id == currentId && it.avatarRevision == change.revision
        } && (change.avatar?.length?.let { it in 1..699052 } ?: change.revision.isNotBlank())
        AccessOperation.External -> manager && grants.any { it.permissions == change.permissions } &&
            validName(change.subject) && validName(change.provider) &&
            change.identity.isNotBlank() && change.identity.length <= 256 && change.identity.none { it.isISOControl() }
        AccessOperation.Role -> change.id != currentId && change.id != "owner" &&
            grants.any { it.permissions == change.permissions } && people.any { person ->
                val pair = person.pair
                person.id == change.id && pair != null && pair.subject == change.subject &&
                    pair.permissions.joinToString() == change.revision
            }
        AccessOperation.Evict, AccessOperation.Scope -> manager && change.session?.let {
            it.id == change.id && it.allowed(this) && change.workspaceId?.isBlank() != true &&
                (change.op != AccessOperation.Scope || held.containsAll(AccessGrant.Owner.permissions))
        } == true
        AccessOperation.Invite -> validName(change.subject) &&
            grants.any { it.permissions == change.permissions }
        AccessOperation.Rename -> validName(change.subject) && change.id == currentId
        AccessOperation.Pair -> people.any { it.pair == change }
        AccessOperation.Remove -> people.any { it.remove == change }
        AccessOperation.SignOut -> people.any { it.devices.any { d -> d.signOut == change } }
        AccessOperation.Revoke -> invitations.any { it.revoke == change }
        else -> change in policies
    }

    private fun validName(name: String) =
        name.isNotBlank() && name.length <= 128 && name.none { it.isISOControl() }
}

private fun Json.displayName() = str("label", ui("未命名")).filterNot { it.isISOControl() }.take(128)

internal fun hostAccess(
    info: Json,
    status: Json,
    directory: Json,
    deviceKey: String,
    now: Instant = Instant.now(),
): HostAccess {
    val me = status.getJSONObject("currentAccount")
    val policy = status.getJSONObject("policy")
    val mode = policy.getString("mode")
    require(mode in listOf("protected", "open") && me.id.isNotEmpty() && !me.getBoolean("service"))
    require(info.obj("currentAccount").str("id", me.id) == me.id)
    val granted = me.values("permissions").toSet()
    val held = if (info.has("permissions")) granted.intersect(info.values("permissions").toSet()) else granted
    val manager = "access.manage" in held
    val locked = policy.getBoolean("relayRequiresAuth")
    val password = info.optBoolean("passwordConfigured")
    val fixed = password && !info.obj("features").optBoolean("independentHostPassword")
    val protected = mode == "protected"
    fun canTouch(id: String) = (id == me.id || manager) && (id != "owner" || me.id == "owner")

    val accounts = directory.getJSONArray("accounts").objects()
    val people = (accounts + me).distinctBy { it.id }.filter {
        it.id.isNotEmpty() && !it.optBoolean("service", true) && (manager || it.id == me.id)
    }.sortedByDescending { it.id == me.id }.map { account ->
        val id = account.id
        val label = account.displayName()
        val permissions = (if (id == me.id) me else account).values("permissions")
        val role = when {
            id == "owner" -> ui("内置所有者")
            "access.manage" in permissions -> ui("管理者")
            else -> ui("协作者")
        }
        val devices = account.rows("credentials").filter {
            it.id.isNotBlank() && it.str("accountId") == id && it.has("revokedAt") && it.isNull("revokedAt")
        }.map {
            val current = info.str("currentCredentialId") == it.id ||
                (deviceKey.isNotEmpty() && it.str("publicKeyB64") == deviceKey)
            val identified = info.has("currentCredentialId") ||
                (deviceKey.isNotEmpty() && it.str("publicKeyB64").isNotEmpty())
            val name = it.displayName() + "  " + it.id.takeLast(6)
            val signOut = if (canTouch(id) && identified && !current)
                AccessChange(AccessOperation.SignOut, it.id, "$label / $name") else null
            SavedDevice(it.id, name, it.str("lastUsedAt"), current, signOut)
        }.sortedWith(compareByDescending<SavedDevice> { it.current }.thenByDescending { it.lastUsed })
        val target = "$label  $role  ${id.takeLast(6)}"
        val pair = if (manager && canTouch(id) && permissions.isNotEmpty() && held.containsAll(permissions))
            AccessChange(AccessOperation.Pair, id, target, permissions) else null
        val remove = if (manager && id != me.id && id != "owner" && devices.none { it.current })
            AccessChange(AccessOperation.Remove, id, target) else null
        AccessPerson(id, label, role, devices, pair, remove, account.str("avatarRevision"))
    }
    val invitations = if (!manager) emptyList() else directory.rows("invitations").mapNotNull {
        val expires = runCatching { Instant.parse(it.str("expiresAt")) }.getOrNull()
        if (expires == null || expires <= now || it.id.isBlank()) return@mapNotNull null
        val target = it.str("targetAccountId")
        val person = people.find { p -> p.id == target }
        val role = person?.role ?: if ("access.manage" in it.values("targetPermissions")) ui("管理者") else ui("协作者")
        val name = it.str("targetLabel", person?.name ?: ui("新成员")) + "  $role  " + it.id.takeLast(6)
        val revoke = if (canTouch(target)) AccessChange(AccessOperation.Revoke, it.id, name) else null
        PendingInvite(it.id, name, expires, revoke)
    }.sortedBy { it.expiresAt }
    val grants = AccessGrant.entries.filter { manager && protected && held.containsAll(it.permissions) }
    val policies = buildList {
        if (manager && !fixed) {
            // Opening a host implicitly grants all owner permissions to unauthenticated clients.
            if (!protected) add(AccessChange(AccessOperation.Protect))
            else if (held.containsAll(AccessGrant.Owner.permissions)) add(AccessChange(AccessOperation.Open))
            if (!protected && !locked && !password) add(AccessChange(AccessOperation.LockRelay))
        }
    }
    return HostAccess(me.id, manager, protected, locked, password, people, invitations, grants, policies, held)
}
