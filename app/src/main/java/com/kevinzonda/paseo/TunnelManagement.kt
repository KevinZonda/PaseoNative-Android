package com.kevinzonda.paseo

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive

private data class TunnelDraft(val script: String = "", val port: String = "")

private data class TunnelConfirmation(
    val request: TunnelRequest,
    val target: String,
    val provider: String,
    val service: TunnelDraft? = null,
)

private fun Json.providerName() = str("label", id)

private fun Json.availableTunnelProvider() = id.isNotBlank() && obj("availability").str("status") == "available"

private fun Json.tunnelStatus(): String = when (str("state")) {
    "connecting" -> ui("连接中")
    "ready" -> ui("已连接")
    "reconnecting" -> ui("重连中")
    "closed" -> ui("已关闭")
    "error" -> ui("连接失败")
    else -> str("state")
}

private fun tunnelAddress(host: String, port: String) =
    if (':' in host && !host.startsWith("[")) "[$host]:$port" else "$host:$port"

@Composable
private fun TunnelHint(text: String) = Hint(text, Modifier.padding(horizontal = 17.dp, vertical = 8.dp))

@Composable
internal fun TunnelManagement(m: PaseoModel, close: () -> Unit) {
    val client = m.daemon
    val info = m.info
    if (client == null || !info.supportsTunnels()) {
        PaseoSheet(close, title = ui("隧道管理")) { TunnelHint(ui("当前连接不支持查看隧道")) }
        return
    }
    val manage = info.canManageTunnels()
    val workspace = if (info.canListTunnelServices()) m.workspaceId else ""
    key(client, workspace, manage) {
        TunnelPanel(m, client, workspace, manage, close)
    }
}

@Composable
private fun TunnelPanel(m: PaseoModel, client: Daemon, workspace: String, manage: Boolean, close: () -> Unit) {
    val owner = m.activeSession ?: return
    val panel = rememberCoroutineScope()
    val change = owner.tunnelChange
    val busy = change?.pending == true
    // Always re-read exposures after an attempted write, including a timeout or disconnect.
    var revision by remember { mutableIntStateOf(0) }
    val refresh = revision to change?.takeUnless { busy }
    var pending by remember { mutableStateOf<TunnelConfirmation?>(null) }
    var draft by remember { mutableStateOf<TunnelDraft?>(null) }
    var providers by remember(refresh) { mutableStateOf<List<Json>?>(null) }
    var exposures by remember(refresh) { mutableStateOf<List<Json>?>(null) }
    var services by remember(refresh) { mutableStateOf(emptyList<Json>()) }
    var listError by remember(refresh) { mutableStateOf("") }
    var providerError by remember(refresh) { mutableStateOf("") }
    var serviceError by remember(refresh) { mutableStateOf("") }

    suspend fun loadServices() =
        client.rpc("workspace.script.list.request", json("workspaceId" to workspace)).rows("scripts")
            .filter { it.str("scriptName").isNotBlank() }

    LaunchedEffect(refresh) {
        try {
            client.tunnelEvents.watch(
                subscribe = { client.rpc("tunnel.exposures.list.request", json("observe" to true), timeout = 10000) },
                release = client::release,
            ) { exposures = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listError = e.message ?: ui("隧道状态已过期，请刷新")
        }
    }
    LaunchedEffect(refresh) {
        try {
            providers = client.rpc("tunnel.providers.list.request").rows("providers")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            providerError = e.message ?: ui("无法获取隧道提供方")
        }
    }
    LaunchedEffect(refresh) {
        if (workspace.isBlank()) return@LaunchedEffect
        try {
            services = loadServices()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            serviceError = e.message ?: ui("无法获取工作区服务")
        }
    }

    val hostName = client.host.name
    val workspaceName = m.space?.title ?: workspace
    val current = draft
    val canAct = manage && !busy && exposures != null && listError.isBlank()
    val canOpen = canAct && providers.orEmpty().any { it.availableTunnelProvider() }
    PaseoSheet(
        close, title = if (current == null) ui("隧道管理") else ui("开启隧道"), scrollable = true,
        back = if (current == null) null else sheetAction(I.ArrowBack, ui("返回")) { draft = null },
        trailing = if (busy) null else sheetAction(I.Refresh, ui("刷新")) {
            if (owner.tunnelChange?.pending != true) {
                owner.tunnelChange = null
                revision++
            }
        },
    ) {
        TunnelHint(if (manage) hostName else ui("{0}（只读）", hostName))
        if (change != null) TunnelHint(change.target + "  " + change.status)
        if (busy) TunnelHint(ui("关闭面板不会取消隧道操作，请返回隧道管理查看结果。"))
        listOf(listError, providerError, serviceError).filter { it.isNotBlank() }.forEach { TunnelHint(it) }
        if (current != null) {
            TunnelEditor(current, workspace, workspaceName, providers.orEmpty(), canOpen) { pending = it }
        } else {
            Section(ui("主机隧道"), Modifier.padding(horizontal = 11.dp))
            if (exposures == null && listError.isBlank()) TunnelHint(ui("加载中…"))
            if (exposures?.isEmpty() == true) TunnelHint(ui("暂无隧道"))
            if (canOpen) Line(I.Add, ui("开启隧道")) { draft = TunnelDraft() }
            exposures.orEmpty().forEach { exposure ->
                val script = services.find { it.serviceTunnelId(workspace) == exposure.id }
                val target = exposure.obj("target")
                val address = tunnelAddress(target.str("host"), target.str("port"))
                val name = if (script == null) target.str("label")
                    else workspaceName + "  " + script.str("scriptName")
                val title = if (name.isBlank()) address else "$name  $address"
                val providerId = exposure.str("providerId")
                val provider = providers?.find { it.id == providerId }?.providerName() ?: providerId
                val request = if (script != null) serviceTunnel(workspace, script.str("scriptName"))
                    else closeTunnel(exposure.id)
                TunnelRow(exposure, title, provider, canAct && request != null) {
                    if (request != null) pending = TunnelConfirmation(request, title, provider)
                }
            }
            val available = services.filter { service ->
                service.runningTunnelService() &&
                    exposures.orEmpty().none { it.id == service.serviceTunnelId(workspace) }
            }
            if (canOpen && available.isNotEmpty()) {
                Section(ui("工作区服务 {0}", workspaceName), Modifier.padding(horizontal = 11.dp))
                available.forEach { service ->
                    val name = service.str("scriptName")
                    val port = service.str("port")
                    Line(I.Terminal, name, ui("为端口 {0} 开启隧道", port)) {
                        draft = TunnelDraft(name, port)
                    }
                }
            }
            Section(ui("隧道提供方"), Modifier.padding(horizontal = 11.dp))
            if (providers == null && providerError.isBlank()) TunnelHint(ui("加载中…"))
            if (providers?.isEmpty() == true) TunnelHint(ui("主机未配置隧道提供方"))
            providers.orEmpty().forEach { provider ->
                val state = provider.obj("availability")
                val ready = provider.availableTunnelProvider()
                val details = if (ready) state.str("detail", provider.str("description", ui("可用")))
                    else listOf(state.str("reason", ui("不可用")), state.str("fixHint")).joinToString("\n").trim()
                Line(if (ready) I.CloudCheck else I.CloudOff, provider.providerName(), details, unlimitedSubtitle = true)
            }
        }
    }

    pending?.let { action ->
        val opening = action.request.type.endsWith(".open.request")
        val title = if (opening) ui("开启隧道") else ui("关闭隧道")
        val warning = if (opening) ui("任何获得公网链接的人都有可能访问此服务。请确认服务可以对外开放。")
            else ui("关闭后，现有链接将无法访问此服务。")
        Confirm(title, "$hostName  " + action.provider + "\n" + action.target + "\n\n$warning",
            { pending = null }, title, dangerous = true) {
            if (owner.tunnelChange?.pending == true || owner.daemon !== client || owner !== m.activeSession) return@Confirm
            val operation = HostWrite<Unit>("$title  " + action.target)
            owner.tunnelChange = operation
            draft = null
            m.hostAction(owner) { socket ->
                operation.submit(
                    ui("隧道操作结果未确认，请核对公网访问状态。"), ui("隧道操作失败"),
                    disconnected = { owner.daemon !== socket || socket.closed.isCompleted },
                ) {
                    // A service name can now point at another port after a restart.
                    val service = action.service
                    if (service != null) {
                        check(loadServices().any {
                            it.runningTunnelService() && it.str("scriptName") == service.script &&
                                it.str("port") == service.port && it.isNull("tunnel")
                        }) { ui("服务已变化，请重新确认") }
                    }
                    check(owner.daemon === client && owner.info.canManageTunnels() &&
                        (workspace.isBlank() || owner.info.canListTunnelServices())) {
                        ui("当前连接不支持管理隧道")
                    }
                    // The daemon itself allows 30 seconds for provider startup.
                    client.rpc(action.request.type, action.request.fields, timeout = 45_000)
                }
                if (!panel.isActive && owner === m.activeSession && owner.tunnelChange === operation) {
                    m.error = operation.target + "  " + operation.status
                }
            }
        }
    }
}

@Composable
private fun TunnelEditor(
    draft: TunnelDraft,
    workspace: String,
    workspaceName: String,
    providers: List<Json>,
    enabled: Boolean,
    confirm: (TunnelConfirmation) -> Unit,
) {
    val available = providers.filter { it.availableTunnelProvider() }
    var selected by remember(draft) { mutableStateOf(available.firstOrNull()?.id) }
    var host by remember(draft) { mutableStateOf("127.0.0.1") }
    var port by remember(draft) { mutableStateOf(draft.port) }
    val provider = available.find { it.id == selected }
    val service = draft.script.isNotBlank()
    val target = if (service) workspaceName + "  " + draft.script + "  " + ui("端口 {0}", port)
        else tunnelAddress(host, port)
    val request = when {
        provider == null -> null
        service -> serviceTunnel(workspace, draft.script, provider.id)
        else -> openTunnel(provider.id, host, port)
    }
    Section(ui("隧道目标"), Modifier.padding(horizontal = 11.dp))
    if (service) Line(I.Terminal, target)
    else {
        Field(host, ui("目标主机"), Modifier.padding(horizontal = 12.dp)) { host = it.trim() }
        Spacer(Modifier.height(8.dp))
        Field(port, ui("端口"), Modifier.padding(horizontal = 12.dp)) { port = it.trim() }
        if (port.isNotBlank() && request == null) TunnelHint(ui("请输入有效主机名或 IP，端口范围为 1–65535"))
    }
    Section(ui("隧道提供方"), Modifier.padding(horizontal = 11.dp))
    ChoiceGroup {
        available.forEach {
            ChoiceRow(it.providerName(), it.id == selected, it.str("description")) { selected = it.id }
        }
    }
    Cta(ui("开启隧道"), enabled && request != null, Modifier.padding(12.dp)) {
        if (request != null && provider != null)
            confirm(TunnelConfirmation(request, target, provider.providerName(), if (service) draft else null))
    }
}

@Composable
private fun TunnelRow(row: Json, title: String, provider: String, canClose: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val url = row.str("url")
    val details = listOf("$provider  " + row.tunnelStatus(), url, row.str("detail"), row.str("error"))
        .filter { it.isNotBlank() }.joinToString("\n")
    Line(I.Public, title, details, unlimitedSubtitle = true, end = {
        if (url.isNotBlank()) Action(I.ContentCopy, ui("复制链接")) {
            val clip = ClipData.newPlainText("Paseo", url)
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        }
        if (canClose) Action(I.StopCircle, ui("关闭隧道"), tint = palette.error, click = close)
    })
}
