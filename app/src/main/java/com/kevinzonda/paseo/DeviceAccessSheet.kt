package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private class AccessSheetState(val m: PaseoModel, val client: Daemon, val host: Host) {
    private val lock = Mutex()
    private var subscription = ""
    private var refresh by mutableIntStateOf(0)
    var data by mutableStateOf<HostAccess?>(null)
    var loadedInfo by mutableStateOf<Json?>(null)
    var sessions by mutableStateOf<List<Json>?>(null)
    var message by mutableStateOf("")
    var busy by mutableStateOf(false)
    var invite by mutableStateOf<DeviceInvite?>(null)
    var pending by mutableStateOf<AccessChange?>(null)
    private val directAddress = inviteAddress(host.endpoint)
    var address by mutableStateOf(directAddress)

    fun reload() {
        message = ""
        pending = null
        refresh++
    }

    private fun checkHost(info: Json) {
        check(m.active?.uid == host.uid && m.daemon === client && !client.closed.isCompleted &&
            info === m.info && info.str("serverId") == host.endpoint.id)
    }

    private suspend fun read(observe: Boolean = false): HostAccess {
        val info = m.info
        checkHost(info)
        val status = client.rpc("access.status.get.request")
        val accounts = if (observe && subscription.isEmpty() &&
            info.obj("features").optBoolean("ownedSubscriptions")
        ) {
            // Finish acquiring the subscription ID even if the sheet closes during the request.
            withContext(NonCancellable) {
                client.rpc("access.accounts.list.request", json("observe" to true), 8000)
                    .also { subscription = it.str("subscriptionId") }
            }
        } else client.rpc("access.accounts.list.request")
        currentCoroutineContext().ensureActive()
        checkHost(info)
        val parsed = hostAccess(info, status, accounts, host.publicKey)
        if (!parsed.manager || accounts.optJSONArray("invitations") != null) return parsed
        // Older directory snapshots omit invitations even for managers.
        val invites = client.rpc("access.invitation.list.request")
        checkHost(info)
        accounts.put("invitations", invites.getJSONArray("invitations"))
        return hostAccess(info, status, accounts, host.publicKey)
    }

    suspend fun watch() {
        try {
            snapshotFlow { Triple(m.info, m.accessRevision, refresh) }.conflate().collect {
                lock.withLock {
                    val info = m.info
                    val latest = try {
                        read(observe = true)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        data = null
                        pending = null
                        invite = null
                        sessions = null
                        message = ui("无法读取主机授权。请检查连接和账号权限后重试。")
                        return@withLock
                    }
                    loadedInfo = info
                    if (data?.currentId != latest.currentId) pending = null
                    data = latest
                    pending = pending?.takeIf { latest.allows(it) }
                    invite = invite?.takeIf { link -> latest.invitations.any { it.id == link.id } }
                    sessions = null
                    if (latest.manager) {
                        if (directAddress == null && info.obj("features").optBoolean("daemonStatusRpc")) {
                            address = try {
                                val offer = client.rpc("daemon.get_pairing_offer.request", timeout = 5000)
                                offeredInviteAddress(host.endpoint, offer)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                null
                            }
                        }
                        sessions = try {
                            client.rpc("daemon.clients.list.request", timeout = 5000).rows("sessions")
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            null
                        }
                    }
                }
            }
        } finally {
            if (subscription.isNotEmpty() && !client.closed.isCompleted) withContext(NonCancellable) {
                runCatching { client.rpc("subscription.release.request", json("subscriptionId" to subscription), 3000) }
            }
        }
    }

    suspend fun confirm(previous: HostAccess, change: AccessChange) {
        if (busy) return
        pending = null
        busy = true
        message = ""
        try {
            lock.withLock {
                val info = m.info
                val latest = read()
                if (latest.currentId != previous.currentId || latest.password != previous.password ||
                    latest.protected != previous.protected || latest.relayLocked != previous.relayLocked ||
                    !latest.allows(change)
                ) {
                    message = ui("账号、目标或权限已改变，请重新确认。")
                    return@withLock
                }
                val target = if (change.createsInvite) checkNotNull(address) else null
                if (change.session != null) {
                    checkHost(info)
                    val sessions = client.rpc("daemon.clients.list.request", timeout = 5000).rows("sessions")
                    if (!change.matchesConnection(sessions, m.spaces)) {
                        message = ui("账号、目标或权限已改变，请重新确认。")
                        return@withLock
                    }
                }
                checkHost(info)
                val reply = client.rpc(change.op.rpc, change.fields())
                if (client !== m.daemon || host.uid != m.active?.uid) return@withLock
                if (!change.accepted(reply)) {
                    message = ui("主机未确认更改，目标可能已失效。")
                } else if (target != null) {
                    val item = reply.getJSONObject("invitation")
                    invite = DeviceInvite(item.id, Instant.parse(item.getString("expiresAt")), target, reply.getString("token"))
                } else {
                    message = ui("已完成 · ") + change.op.title
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            message = ui("未能确认更改。请检查主机权限，并刷新核对结果后再试。")
        } finally {
            data = null
            refresh++
            busy = false
        }
    }
}

@Composable
internal fun DeviceAccessEntry(m: PaseoModel) {
    val host = m.active ?: return
    val client = m.daemon
    val available = m.info.obj("features").optBoolean("daemonAccounts")
    var open by remember(client, host.uid) { mutableStateOf(false) }
    Panel(Modifier.padding(top = 8.dp)) {
        val summary = when {
            client == null -> ui("重新连接后可管理授权")
            !available -> ui("主机版本不支持账号授权管理")
            else -> ui("查看账号、设备和邀请")
        }
        Line(I.Devices, ui("设备与授权"), summary, click = if (available && client != null) ({ open = true }) else null)
    }
    if (open && available && client != null) key(client, host.uid) {
        val state = remember { AccessSheetState(m, client, host) }
        LaunchedEffect(state) { state.watch() }
        Sheet(ui("设备与授权 · ") + host.name, { open = false }) { AccessContents(state) }
    }
}

@Composable
private fun AccessContents(state: AccessSheetState) {
    val scope = rememberCoroutineScope()
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(state) {
        while (isActive) {
            delay(1000)
            now = Instant.now()
            if (state.invite?.expiry?.let { it <= now } == true) state.invite = null
        }
    }
    if (state.busy) {
        Hint(ui("正在核对并提交…"), Modifier.padding(20.dp))
        return
    }
    if (state.message.isNotBlank()) Hint(state.message, Modifier.padding(16.dp))
    val access = state.data?.takeIf { state.loadedInfo === state.m.info }
    if (access == null) {
        if (state.message.isBlank()) Hint(ui("正在读取主机授权…"), Modifier.padding(20.dp))
        else Line(I.Refresh, ui("重新读取"), click = state::reload)
        return
    }
    state.invite?.let { ShareDeviceInvite(it) { state.invite = null } }
    state.pending?.let { action ->
        Confirm(
            action.op.title + "？",
            state.host.name + "\n" + action.explanation(access),
            { state.pending = null },
            action.op.title,
            dangerous = action.op in setOf(AccessOperation.Role, AccessOperation.External, AccessOperation.Evict,
                AccessOperation.Scope, AccessOperation.Remove, AccessOperation.Revoke, AccessOperation.Open,
                AccessOperation.LockRelay, AccessOperation.SignOut),
        ) { scope.launch { state.confirm(access, action) } }
    }
    val ask = { change: AccessChange -> state.pending = change }
    val rule = when {
        access.password -> ui("新设备可用主机密码或邀请登录")
        access.protected -> ui("新设备需要邀请才能登录")
        access.relayLocked -> ui("直连无需登录，中继需验证")
        else -> ui("直连和中继均无需登录")
    }
    Line(I.Security, if (access.protected) ui("访问控制已开启") else ui("访问控制已关闭"), rule,
        end = { Action(I.Refresh, ui("刷新授权"), click = state::reload) })
    if (!access.manager) {
        Hint(ui("权限不足，仅可查看自己的账号、修改名称或退出其他已授权设备。"), Modifier.padding(16.dp))
    } else {
        access.policies.forEach { action ->
            Line(I.Lock, action.op.title, color = accent) { ask(action) }
        }
        if (access.policies.isEmpty()) {
            val fixed = access.password && !state.m.info.obj("features").optBoolean("independentHostPassword")
            Hint(if (fixed) ui("主机密码要求保持访问控制开启。") else ui("关闭访问控制需要完整管理权限。"),
                Modifier.padding(horizontal = 16.dp))
        }
        if (state.address == null)
            Hint(ui("当前连接地址无法分享。请通过中继或可达的直连地址连接后再邀请。"), Modifier.padding(16.dp))
    }
    access.people.forEach { person ->
        val self = person.id == access.currentId
        Section(if (self) ui("我的账号") else ui("共享账号"))
        Line(I.Person, person.name, person.role + " · " + person.id.takeLast(6))
        if (self) {
            RenameAccessPerson(person, access, ask)
            key(state.client, person.id, person.avatarRevision) {
                AccessAvatar(state.client, person, ask)
            }
        } else AccessRolePicker(person, access, ask)
        if (person.devices.isEmpty()) Hint(ui("没有已授权设备"), Modifier.padding(horizontal = 16.dp))
        person.devices.forEach { device ->
            val online = state.sessions?.any { it.str("credentialId") == device.id && it.optInt("socketCount") > 0 }
            val status = when {
                device.current -> ui("本机")
                online == true -> ui("在线")
                online == false -> ui("离线")
                else -> ui("已授权")
            }
            Line(I.Devices, device.name, ui("{0} · 最近使用 ", status) + stamp(device.lastUsed), end = {
                device.signOut?.let { action ->
                    LinkButton({ ask(action) }) { Text(ui("退出"), color = palette.error) }
                }
            })
        }
        if (state.address != null) person.pair?.let { Line(I.Add, it.op.title, color = accent) { ask(it) } }
        person.remove?.let { Line(I.PersonRemove, it.op.title, color = palette.error) { ask(it) } }
    }
    if (!access.manager) return
    AccessSessions(state.sessions, access, state.m.spaces, ask)
    Section(ui("待使用的邀请"))
    val active = access.invitations.filter { it.expiresAt > now }
    if (active.isEmpty()) Hint(ui("暂无有效邀请"), Modifier.padding(horizontal = 16.dp))
    active.forEach { item ->
        Line(I.Schedule, item.name, stamp(item.expiresAt.toString()) + ui(" 到期"), end = {
            item.revoke?.let { action -> LinkButton({ ask(action) }) { Text(ui("撤销"), color = palette.error) } }
        })
    }
    if (!access.protected) Hint(ui("开启访问控制后可邀请新成员。"), Modifier.padding(16.dp))
    else if (access.grants.isEmpty()) Hint(ui("当前权限不足以授予新成员完整角色。"), Modifier.padding(16.dp))
    else if (state.address != null) InviteAccessPerson(access, ask)
    ExternalAccessForm(access, ask)
}

@Composable
private fun RenameAccessPerson(person: AccessPerson, access: HostAccess, ask: (AccessChange) -> Unit) {
    var editing by remember(person.id) { mutableStateOf(false) }
    Line(I.Edit, ui("修改我的名称"), color = accent) { editing = true }
    if (editing) Prompt(ui("修改我的名称"), person.name, ui("1–128 个字符"), { editing = false }) { name ->
        val action = AccessChange(AccessOperation.Rename, person.id, name)
        if (access.allows(action) && name != person.name) ask(action)
    }
}

@Composable
private fun InviteAccessPerson(access: HostAccess, ask: (AccessChange) -> Unit) {
    val grants = access.grants.sortedBy { it == AccessGrant.Owner }
    var selected by remember(grants) { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    Section(ui("邀请新成员"))
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Field(name, ui("成员名称（最多 128 个字符）")) { name = it.take(128) }
        if (grants.size > 1) SelectRow(ui("授权角色"), grants.map { it.title }, selected, inset = 0.dp) { selected = it }
        else Tag(grants.first().title)
        Hint(ui("协作者可查看会话、运行任务并以主机用户身份操作文件。管理者还可以修改主机设置和管理其他账号。"))
        val action = AccessChange(AccessOperation.Invite, subject = name.trim(), permissions = grants[selected].permissions)
        Cta(ui("创建一次性邀请"), enabled = access.allows(action)) { ask(action) }
    }
}

private fun AccessChange.explanation(access: HostAccess): String {
    val reentry = when {
        access.password -> ui("持有主机密码的人仍可重新登录。")
        !access.protected -> ui("当前允许免登录直连，设备仍可重新接入。")
        else -> ui("重新接入需要新邀请。")
    }
    val invite = ui("链接 10 分钟内有效，任何持有链接的人都能使用一次。")
    return when (op) {
        AccessOperation.Avatar -> if (avatar == null) ui("将我的头像恢复为默认头像。")
            else ui("将所选照片居中裁剪为正方形，并上传为我的账号头像。")
        AccessOperation.Role -> ui("将「{0}」的权限替换为{1}的全部权限。", subject,
            AccessGrant.entries.first { it.permissions == permissions }.title)
        AccessOperation.External -> ui("提供方 {0}，用户标识 {1}。将创建或覆盖匹配账号的名称和权限，设为「{2}」和{3}角色。不会恢复已撤销的账号。",
            provider, identity, subject, AccessGrant.entries.first { it.permissions == permissions }.title)
        AccessOperation.Evict -> ui("断开「{0}」的当前连接。设备凭据仍有效，可以重新连接。", session!!.description)
        AccessOperation.Scope -> if (workspaceId == null)
            ui("移除「{0}」的所有项目、工作区和路径限制。账号权限仍然生效。", session!!.description)
            else ui("将「{0}」的范围替换为工作区「{1}」。原有的项目和路径限制会被清除。", session!!.description, subject + " · " + workspaceId)
        AccessOperation.Protect -> ui("本机将保持登录。其他未验证连接可能断开，中继将永久要求验证。")
        AccessOperation.Open -> if (access.password) ui("关闭后主机密码仍有效，中继仍要求验证。")
            else ui("任何可以直连主机的人都能以所有者身份访问。中继仍要求验证。")
        AccessOperation.LockRelay -> ui("中继将永久要求验证，未验证的中继连接可能断开。直连方式不变。此操作无法撤销。")
        AccessOperation.SignOut -> ui("撤销「{0}」的凭据并断开该设备的连接。{1}", subject, reentry)
        AccessOperation.Remove -> ui("移除「{0}」并撤销此账号下所有设备的授权。{1}", subject, reentry)
        AccessOperation.Revoke -> ui("「{0}」的未使用邀请将失效，已接入的设备不受影响。", subject)
        AccessOperation.Pair -> ui("新设备将继承「{0}」的全部权限。{1}", subject, invite)
        AccessOperation.Invite -> {
            val role = AccessGrant.entries.first { it.permissions == permissions }.title
            ui("以{0}身份邀请「{1}」。{2}", role, subject, invite)
        }
        AccessOperation.Rename -> ui("将主机上的账号名称改为「{0}」。", subject)
    }
}
