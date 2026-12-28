package com.kevinzonda.paseo.feature.host

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.SelectRow
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.OptionPicker
import com.kevinzonda.paseo.ui.PickerOption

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
    val description get() = name + "  " + account + "  " + id.takeLast(6)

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

@Composable
internal fun AccessSessions(
    rows: List<Json>?, access: HostAccess, spaces: List<Json>, ask: (AccessChange) -> Unit,
) {
    val online = rows.orEmpty().mapNotNull(AccessConnection::read)
    if (online.isEmpty()) return
    PanelSection(ui("在线连接"), inset = LineInset)
    var expanded by remember { mutableStateOf<AccessConnection?>(null) }
    for (session in online) key(session) {
        val account = access.people.firstOrNull { it.id == session.account }?.name ?: session.account
        val editable = session.allowed(access)
        val status = if (session.current) ui("本机  ") else ""
        Line(I.Devices, session.name, status + account + "  " + session.transport + "  " + session.id.takeLast(6),
            click = if (!editable) null else ({ expanded = if (expanded == session) null else session }))
        if (editable && expanded == session) {
            val evict = AccessChange(AccessOperation.Evict, session.id, session = session)
            Line(I.PersonRemove, evict.op.title, color = palette.error) { ask(evict) }
            val action = evict.copy(op = AccessOperation.Scope)
            if (access.allows(action)) {
                val targets = spaces.filter { it.id.isNotBlank() }
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Hint(ui("主机未提供现有范围。替换会清除之前的项目、工作区和路径限制，仅影响这次连接。"))
                    if (targets.isNotEmpty()) {
                        var selected by remember { mutableStateOf("") }
                        OptionPicker(ui("仅允许工作区"), selected, targets.map {
                            PickerOption(it.id, it.title, it.id)
                        }, inset = 0.dp, showDetail = true) { selected = it }
                        val chosen = targets.singleOrNull { it.id == selected }
                        Cta(ui("仅允许此工作区"), enabled = chosen != null) {
                            if (chosen != null) ask(action.copy(workspaceId = chosen.id, subject = chosen.title))
                        }
                    }
                    LinkButton({ ask(action) }) { Text(ui("清除连接范围限制"), color = palette.error) }
                }
            }
        }
    }
}

@Composable
internal fun ExternalAccessForm(access: HostAccess, ask: (AccessChange) -> Unit) {
    val grants = access.grants.sortedBy { it == AccessGrant.Owner }
    if (grants.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Line(I.Person, ui("外部身份账号"), ui("按提供方和用户标识创建或更新账号")) { open = !open }
    if (!open) return
    var provider by remember { mutableStateOf("") }
    var identity by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var selected by remember(grants) { mutableIntStateOf(0) }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Truncating an external key could silently update a different account.
        Field(provider, ui("身份提供方")) { provider = it }
        Field(identity, ui("外部用户标识")) { identity = it }
        Field(name, ui("成员名称（最多 128 个字符）")) { name = it }
        if (grants.size > 1) SelectRow(ui("授权角色"), grants.map { it.title }, selected, inset = 0.dp) { selected = it }
        else Tag(grants.first().title)
        val action = AccessChange(AccessOperation.External, subject = name.trim(), provider = provider.trim(),
            identity = identity.trim(), permissions = grants[selected].permissions)
        Cta(action.op.title, enabled = access.allows(action)) { ask(action) }
    }
}

@Composable
internal fun AccessRolePicker(person: AccessPerson, access: HostAccess, ask: (AccessChange) -> Unit) {
    val pair = person.pair ?: return
    for (role in access.grants) {
        if (role.permissions.toSet() == pair.permissions.toSet()) continue
        val action = pair.copy(op = AccessOperation.Role, permissions = role.permissions,
            revision = pair.permissions.joinToString())
        if (access.allows(action)) Line(I.Edit, ui("改为{0}", role.title), color = accent) { ask(action) }
    }
}
