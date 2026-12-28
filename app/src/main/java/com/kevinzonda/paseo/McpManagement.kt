package com.kevinzonda.paseo

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*

private const val STATUS = "mcp_server.get_status.request"
private const val ACCESS = "mcp_server.access.list.request"
private const val TOKEN = "mcp_server.tokens.create.request"
private const val CODE = "mcp_server.approval_codes.create.request"
private const val REVOKE = "mcp_server.credentials.revoke.request"
private const val DECIDE = "mcp_server.approvals.decide.request"

// Never retain the issuing reply in a model, saved state or the access listing.
private class McpSecret(val title: String, val value: String, val expires: Instant?)

private class McpAction(
    val title: String,
    val detail: String,
    val request: String,
    val fields: Json,
    val before: McpConfig? = null,
    val approval: Json? = null,
)

private class McpSheet(val model: PaseoModel, val client: Daemon, val info: Json) {
    val rights = McpAccess(info)
    val connected get() = model.daemon === client && model.active?.uid == client.host.uid &&
        model.info === info && !client.closed.isCompleted
    var status by mutableStateOf<Json?>(null)
    var access by mutableStateOf<Json?>(null)
    var statusFailed by mutableStateOf(false)
    var accessFailed by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    var busy by mutableStateOf(false)
    var message by mutableStateOf("")
    var secret by mutableStateOf<McpSecret?>(null)
    var edit by mutableStateOf<McpConfig?>(null)
    var conflict by mutableStateOf<McpConfig?>(null)
    var grant by mutableStateOf<McpGrantForm?>(null)
    var pending by mutableStateOf<McpAction?>(null)

    suspend fun watch(request: String, event: String) {
        val readingStatus = request == STATUS
        if (readingStatus) statusFailed = false else accessFailed = false
        try {
            client.mcpEvents.observe(event, {
                check(connected)
                client.rpc(request, json("observe" to true), timeout = 8000)
            }, client::release) { payload ->
                if (connected) {
                    if (readingStatus) status = payload.getJSONObject("status").also { it.mcpConfig() }
                    else {
                        payload.getJSONArray("credentials")
                        access = payload
                    }
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (readingStatus) {
                status = null
                statusFailed = true
            } else {
                access = null
                accessFailed = true
            }
        }
    }

    suspend fun submit(action: McpAction) {
        if (busy || !connected) return
        busy = true
        message = ""
        grant = null
        try {
            // Recheck the settings used in the warning, or the exact browser awaiting approval.
            action.before?.let {
                val latest = client.rpc(STATUS).getJSONObject("status").mcpConfig()
                if (latest != it) {
                    conflict = latest
                    message = ui("主机设置已变化，请重新核对。")
                    return
                }
            }
            action.approval?.let { previous ->
                val current = client.rpc(ACCESS).rows("approvals").find { it.id == previous.id }
                if (!sameHostValue(previous, current) || Instant.parse(previous.str("expiresAt")) <= Instant.now()) {
                    message = ui("登录请求已变化或过期。")
                    return
                }
            }
            if (!connected) return
            val reply = client.rpc(action.request, action.fields)
            if (!connected) return
            if (action.before != null) edit = null
            when (action.request) {
                TOKEN -> secret = McpSecret(action.title, reply.getString("token"),
                    reply.obj("credential").str("expiresAt").takeIf { it.isNotEmpty() }?.let(Instant::parse))
                CODE -> secret = McpSecret(action.title, reply.getString("code"), Instant.parse(reply.getString("expiresAt")))
                REVOKE -> if (!reply.getBoolean("revoked")) message = ui("凭据已不存在。")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            message = ui("操作未确认。请核对主机状态和授权列表后再试。")
        } finally {
            // Older hosts may return a snapshot without a subscription.
            revision++
            busy = false
        }
    }
}

@Composable
internal fun McpManagement(m: PaseoModel, close: () -> Unit) {
    val state = remember { m.daemon?.let { McpSheet(m, it, m.info) } }
    if (state == null || !state.connected || !state.rights.supported) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val scope = rememberCoroutineScope()
    if (state.rights.status) LaunchedEffect(state.revision) {
        state.watch(STATUS, "mcp_server.status.changed")
    }
    if (state.rights.manage) LaunchedEffect(state.revision) {
        state.watch(ACCESS, "mcp_server.access.changed")
    }
    Sheet(ui("MCP 服务器") + "  " + state.client.host.name, close, dismissEnabled = !state.busy) {
        if (state.busy) {
            Hint(ui("正在核对并提交…"), Modifier.padding(20.dp))
            return@Sheet
        }
        if (state.message.isNotEmpty()) Hint(state.message, Modifier.padding(16.dp))
        if (state.rights.status) {
            val status = state.status
            when {
                state.statusFailed -> Hint(ui("无法读取 MCP 服务器状态。"))
                status == null -> Hint(ui("正在加载…"))
                else -> McpStatus(state, status)
            }
        }
        when {
            !state.rights.manage -> Hint(ui("此设备没有管理 MCP 授权的权限。"), Modifier.padding(16.dp))
            state.accessFailed -> Hint(ui("无法读取 MCP 授权列表。"))
            else -> state.access?.let { McpCredentials(state, it) } ?: Hint(ui("正在加载…"))
        }
        Line(I.Refresh, ui("重新读取")) {
            state.message = ""
            state.revision++
        }
    }
    state.edit?.let { McpSettings(state, it) }
    state.grant?.let { McpGrantEditor(state, it) }
    state.pending?.let { action ->
        Confirm(action.title, state.client.host.name + "\n" + action.detail, { state.pending = null },
            dangerous = action.request == REVOKE || action.before != null) {
            scope.launch { state.submit(action) }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { state.secret = null }
    state.secret?.let { secret -> McpSecretDialog(secret) { state.secret = null } }
}

@Composable
private fun McpStatus(state: McpSheet, status: Json) {
    val config = status.mcpConfig()
    val context = LocalContext.current
    Panel {
        Line(I.Settings, if (config.enabled) ui("已启用") else ui("已停用"), config.authSummary(),
            unlimitedSubtitle = true)
        if (config.publicUrl.isNotBlank()) Line(I.Devices, ui("公共网址"), config.publicUrl)
        status.optJSONObject("tunnel")?.let { tunnel ->
            Line(I.Devices, config.provider + "  " + tunnel.str("state"),
                listOf(tunnel.str("error"), tunnel.str("detail"), tunnel.str("url"),
                    if (tunnel.str("stability") == "ephemeral") ui("隧道重启后地址会改变。") else "")
                    .filter(String::isNotBlank).joinToString("\n"), unlimitedSubtitle = true)
        }
        status.values("mcpUrls").forEach { url ->
            Line(I.ContentCopy, ui("复制 MCP 地址"), url, unlimitedSubtitle = true) {
                state.message = copyMcp(context, url, sensitive = false)
            }
        }
        if (state.rights.network || state.rights.manage)
            Line(I.Tune, ui("配置 MCP 服务器"), color = accent) {
                state.message = ""
                state.conflict = null
                state.edit = config
            }
    }
}

private fun McpConfig.authSummary() = when {
    open -> ui("未启用身份验证。任何可连接的人都将获得以下权限。") + "\n" + defaults.summary()
    oauth && bearer -> "OAuth / Bearer"
    oauth -> "OAuth"
    else -> "Bearer"
}

private fun List<String>.summary() = joinToString(", ").ifEmpty { ui("无权限") }

private fun McpConfig.settingsSummary() = listOf(
    if (enabled) ui("已启用") else ui("已停用"),
    ui("公共网址") + "  " + publicUrl.trim().ifEmpty { ui("无") },
    ui("公网隧道") + "  " + provider.ifEmpty { ui("无") },
    authSummary(),
    if (open) "" else ui("默认权限") + "  " + defaults.summary(),
).filter(String::isNotBlank).joinToString("\n")

@Composable
private fun McpSettings(state: McpSheet, initial: McpConfig) {
    val rights = state.rights
    var original by remember(initial) { mutableStateOf(initial) }
    var config by remember(initial) { mutableStateOf(initial) }
    val providers by produceState<List<Json>?>(null, state) {
        if (rights.network) {
            value = try {
                state.client.rpc("tunnel.providers.list.request", timeout = 8000).rows("providers")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                emptyList()
            }
        }
    }
    Sheet(ui("配置 MCP 服务器"), { state.edit = null }, dismissEnabled = !state.busy) {
        if (state.busy) {
            Hint(ui("正在核对并提交…"), Modifier.padding(20.dp))
            return@Sheet
        }
        if (state.message.isNotEmpty()) Text(state.message, Modifier.padding(16.dp), color = palette.error)
        state.conflict?.let { latest ->
            Line(I.Settings, ui("主机当前设置"), latest.settingsSummary(), unlimitedSubtitle = true)
            Cta(ui("保留我的修改并重新核对"), modifier = Modifier.padding(16.dp)) {
                config = config.rebase(original, latest)
                original = latest
                state.conflict = null
                state.message = ""
            }
        }
        if (rights.network) {
            McpSwitch(ui("启用 MCP 服务器"), config.enabled) { config = config.copy(enabled = it) }
            Field(config.publicUrl, ui("公共网址"), Modifier.padding(horizontal = 16.dp)) {
                config = config.copy(publicUrl = it)
            }
            Hint(ui("例如 https://mcp.example.com，留空可清除。"), Modifier.padding(16.dp))
            Section(ui("公网隧道"))
            ChoiceGroup {
                ChoiceRow(ui("不使用隧道"), config.provider.isEmpty()) { config = config.copy(provider = "") }
                providers?.forEach { provider ->
                    val available = provider.obj("availability")
                    val label = provider.str("label", provider.id)
                    if (available.str("status") == "available") {
                        ChoiceRow(label, provider.id == config.provider, available.str("detail")) {
                            config = config.copy(provider = provider.id)
                        }
                    } else Line(I.Devices, label, available.str("reason"))
                }
            }
            if (providers == null) Hint(ui("正在加载…"))
            if (providers?.isEmpty() == true) Hint(ui("未获取到隧道提供方。"))
            if (config.provider.isNotBlank()) Hint(ui("当前隧道 {0}", config.provider))
        }
        Section(ui("身份验证"))
        if (rights.manage) {
            McpSwitch(ui("Bearer 令牌"), config.bearer) { config = config.copy(bearer = it) }
            if (rights.oauth) McpSwitch(ui("OAuth 登录"), config.oauth) { config = config.copy(oauth = it) }
            Section(ui("未启用身份验证时的默认权限"))
            McpGrantChoices(rights, config.defaults, allowNone = true) {
                config = config.copy(defaults = it?.permissions?.toList().orEmpty())
            }
        }
        val patch = config.patch(original, rights)
        val problem = when {
            !validMcpOrigin(config.publicUrl) -> ui("请输入 HTTPS 域名，不含路径、账号或查询参数。")
            config.open && config.provider.isNotEmpty() -> ui("使用公网隧道时必须启用身份验证。")
            else -> ""
        }
        Hint(if (config.open) config.authSummary() else
            config.authSummary() + "\n" + ui("默认权限") + "  " + config.defaults.summary(), Modifier.padding(16.dp))
        if (problem.isNotEmpty()) Text(problem, Modifier.padding(16.dp), color = palette.error)
        Cta(ui("保存"), state.conflict == null && problem.isEmpty() && patch.length() > 0, Modifier.padding(16.dp)) {
            state.pending = McpAction(ui("配置 MCP 服务器"), config.settingsSummary(),
                "mcp_server.configure.request", patch, before = original)
        }
    }
}

@Composable
private fun McpSwitch(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    SwitchLine(I.Tune, label, checked, change = change)
}

@Composable
private fun McpGrantChoices(rights: McpAccess, selected: List<String>, allowNone: Boolean, choose: (McpGrant?) -> Unit) {
    ChoiceGroup {
        if (allowNone) ChoiceRow(ui("无权限"), selected.isEmpty()) { choose(null) }
        rights.grants.forEach { grant ->
            val label = when (grant) {
                McpGrant.Read -> ui("只读")
                McpGrant.Orchestrate -> ui("读写工作区")
                McpGrant.Full -> ui("管理工作区和自动化")
            }
            ChoiceRow(label, selected.toSet() == grant.permissions.toSet(), grant.permissions.toList().summary()) {
                choose(grant)
            }
        }
    }
}

private class McpGrantForm(val request: String, val title: String, val approval: Json? = null)

private val mcpTimestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
private fun mcpTime(raw: String) = runCatching {
    Instant.parse(raw).atZone(ZoneId.systemDefault()).format(mcpTimestamp)
}.getOrDefault("—")

// Client-supplied names must not inject extra lines or re-order the verification code.
private fun Json.displayField(key: String) = str(key).filterNot {
    it.isISOControl() || it.category == CharCategory.FORMAT ||
        it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR
}.take(256)

private fun Json.browser() = listOf(
    ui("核对验证码 {0}", str("verificationCode")), ui("{0} 到期", mcpTime(str("expiresAt"))),
    displayField("redirectHost"), displayField("clientName"),
).joinToString("\n")

@Composable
private fun McpCredentials(state: McpSheet, access: Json) {
    val canGrant = state.rights.grants.isNotEmpty()
    if (state.rights.oauth) access.rows("approvals").forEach { item ->
        Panel(Modifier.padding(top = 12.dp)) {
            Line(I.Security, ui("待确认的登录"), item.browser(), unlimitedSubtitle = true)
            if (canGrant) Line(I.Check, ui("批准登录"), color = accent) {
                state.grant = McpGrantForm(DECIDE, ui("批准登录"), item)
            }
            Line(I.Lock, ui("拒绝登录"), color = palette.error) {
                state.pending = McpAction(ui("拒绝登录"), item.browser(), DECIDE,
                    mcpDecision(item.id, null), approval = item)
            }
        }
    }
    Section(ui("MCP 授权"))
    if (canGrant) {
        Line(I.Add, ui("创建令牌"), color = accent) { state.grant = McpGrantForm(TOKEN, ui("创建令牌")) }
        if (state.rights.oauth && state.status?.obj("auth")?.optBoolean("oauth") != false) {
            Line(I.Add, ui("创建一次性批准码"), color = accent) {
                state.grant = McpGrantForm(CODE, ui("创建一次性批准码"))
            }
        }
    } else Hint(ui("此设备无法授予预设权限。"))
    val credentials = access.rows("credentials")
    if (credentials.isEmpty()) Hint(ui("暂无 MCP 凭据。"), Modifier.padding(16.dp))
    credentials.forEach { item ->
        val expiry = item.str("expiresAt")
        val used = item.str("lastUsedAt")
        val summary = listOf(
            if (item.str("authKind") == "oauth") "OAuth " + item.displayField("redirectHost") else ui("Bearer 令牌"),
            item.values("permissions").summary(),
            ui("{0} 创建", mcpTime(item.str("createdAt"))),
            if (used.isBlank()) ui("尚未使用") else ui("最近使用 {0}", mcpTime(used)),
            if (expiry.isBlank()) ui("永不过期") else ui("{0} 到期", mcpTime(expiry)),
        ).joinToString("\n")
        Panel(Modifier.padding(top = 8.dp)) {
            Line(I.Lock, item.displayField("label"), summary, unlimitedSubtitle = true)
            Line(I.DeleteOutline, ui("撤销凭据"), color = palette.error) {
                state.pending = McpAction(ui("撤销凭据"), item.displayField("label") + "\n" + summary, REVOKE,
                    json("credentialId" to item.id))
            }
        }
    }
}

@Composable
private fun McpGrantEditor(state: McpSheet, form: McpGrantForm) {
    var grant by remember(form) { mutableStateOf(state.rights.grants.first()) }
    var label by remember(form) { mutableStateOf("") }
    var days by remember(form) { mutableIntStateOf(30) }
    val token = form.request == TOKEN
    Sheet(form.title, { state.grant = null }) {
        if (token) {
            Field(label, ui("令牌名称"), Modifier.padding(16.dp)) {
                if (it.length <= 100 && !it.contains('\u0000')) label = it
            }
            if (state.status?.obj("auth")?.optBoolean("bearerTokens") == false)
                Hint(ui("启用 Bearer 验证后才能使用令牌。"))
            Section(ui("有效期"))
            ChoiceGroup {
                listOf(1, 7, 30, 90, 0).forEach { value ->
                    ChoiceRow(mcpDuration(value), days == value) { days = value }
                }
            }
        }
        form.approval?.let {
            Line(I.Security, ui("请确认登录页上的验证码与此处一致。"), it.browser(), unlimitedSubtitle = true)
        }
        Section(ui("授予权限"))
        McpGrantChoices(state.rights, grant.permissions.toList(), allowNone = false) {
            if (it != null) grant = it
        }
        Cta(form.title, !token || label.isNotBlank(), Modifier.padding(16.dp)) {
            val fields = when {
                token -> grant.tokenFields(label, if (days == 0) null else Instant.now().plusSeconds(86400L * days))
                form.approval != null -> mcpDecision(form.approval.id, grant)
                else -> grant.fields()
            }
            val detail = when {
                token -> label.trim() + "  " + mcpDuration(days)
                form.approval != null -> form.approval.browser()
                else -> ui("拿到批准码的人可以授权一次登录。")
            }
            state.pending = McpAction(form.title, detail + "\n" + grant.permissions.toList().summary(),
                form.request, fields, approval = form.approval)
        }
    }
}

private fun mcpDuration(days: Int) = if (days == 0) ui("永不过期") else ui("{0} 天", days)

private fun copyMcp(context: Context, text: String, sensitive: Boolean): String = runCatching {
    val clip = ClipData.newPlainText("Paseo", text)
    if (sensitive) clip.description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
    if (sensitive) ui("已复制。分享后请清空剪贴板。") else ui("已复制")
}.getOrDefault(ui("复制失败"))

@Composable
private fun McpSecretDialog(secret: McpSecret, close: () -> Unit) {
    val context = LocalContext.current
    var message by remember(secret) { mutableStateOf("") }
    LaunchedEffect(secret) {
        secret.expires?.let { delay((it.toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(0L)) }
            ?: return@LaunchedEffect
        close()
    }
    Dialog(close, DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Panel {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(secret.title)
                Hint(ui("请立即保存。关闭后无法再次查看，仅交给受信任的应用。"))
                Text(secret.value)
                secret.expires?.let { Hint(ui("{0} 到期", mcpTime(it.toString()))) }
                if (message.isNotBlank()) Hint(message)
                Cta(ui("复制")) {
                    if (secret.expires != null && secret.expires <= Instant.now()) close()
                    else message = copyMcp(context, secret.value, sensitive = true)
                }
                Line(I.Check, ui("完成"), click = close)
            }
        }
    }
}
