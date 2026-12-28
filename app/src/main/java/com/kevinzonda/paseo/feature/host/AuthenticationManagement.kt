package com.kevinzonda.paseo.feature.host

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.stamp
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun Json.accountSummary(): String {
    val status = obj("status")
    return when (status.str("status")) {
        "connected" -> listOf(
            ui("已连接"), status.str("accountLabel"),
            if (status.str("via") == "env_override")
                ui("由主机环境变量提供，清除后可管理登录。") + " " + status.str("envKey") else "",
            stamp(status.str("expiresAt")).takeIf { it.isNotEmpty() }?.let { ui("{0} 到期", it) }.orEmpty(),
        ).filter(String::isNotBlank).joinToString("  ")
        "sign_in_required" -> when (status.str("reason")) {
            "missing" -> ui("未登录")
            "expired" -> ui("登录已过期")
            else -> ui("请重新登录")
        }
        "error" -> ui("无法检查账号状态。")
        else -> ui("此登录服务暂不可用。")
    }
}

@Composable
internal fun AuthenticationManagement(m: PaseoModel, close: () -> Unit) {
    val host = remember { m.daemon?.let { AuthenticationHost(m, it, m.info) } }
    if (host == null || !host.current) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val editable = host.info.canEditAuthentication()
    LaunchedEffect(host.revision) { host.observeSources() }
    Sheet(ui("服务登录与授权") + "  " + host.client.host.name, close) {
        val sources = host.sources
        when {
            host.failed -> Hint(ui("无法读取登录服务，请检查连接和权限。"))
            sources == null -> Hint(ui("正在加载…"))
            sources.isEmpty() -> Hint(ui("主机尚未注册登录服务。"))
            else -> Panel {
                sources.forEach { source ->
                    Line(I.Security, source.str("label"), source.accountSummary(), unlimitedSubtitle = true,
                        click = if (editable) ({ host.selected = source }) else null)
                }
            }
        }
        if (!editable) Hint(ui("此设备只能查看登录状态。"), Modifier.padding(16.dp))
        Line(I.Refresh, ui("重新读取")) { host.revision++ }
    }
    if (editable) SelectedServiceLogin(host)
}

@Composable
internal fun SelectedServiceLogin(host: AuthenticationHost, onChanged: () -> Unit = {}) {
    host.selected?.let { source ->
        val context = LocalContext.current
        val login = remember(source) {
            ServiceLogin(host, source, context.getSharedPreferences("login_receipts", Context.MODE_PRIVATE))
        }
        val revision = remember(login) { host.revision }
        ServiceLoginDialog(login) {
            host.selected = null
            if (host.current && revision != host.revision) onChanged()
        }
    }
}

@Composable
private fun ServiceLoginDialog(login: ServiceLogin, close: () -> Unit) {
    val source = login.source
    if (source == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val scope = rememberCoroutineScope()
    val attempt = login.snapshot
    val id = login.attemptId
    val observing = id != null && attempt?.activeLogin() != false
    if (id != null && observing) LaunchedEffect(id, login.retry) { login.observe(id) }
    val dismiss = { if (login.pending != "start") close() }
    Dialog(dismiss, DialogProperties(securePolicy = SecureFlagPolicy.SecureOn, usePlatformDefaultWidth = false)) {
        Box(Modifier.safeDrawingPadding().imePadding().padding(16.dp).widthIn(max = 560.dp)) {
            Panel {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(login.host.client.host.name + "  " + source.str("label"))
                    Hint(source.accountSummary())
                    if (login.notice.isNotBlank()) Hint(login.notice)
                    if (login.pending.isNotEmpty()) Hint(ui("正在核对并提交…"))
                    if (login.lost) Hint(ui("无法确认登录进度，请重新读取或重试登录。"))
                    if (attempt != null) LoginProgress(login, attempt, scope)
                    if (observing) {
                        if (attempt == null && !login.lost) Hint(ui("正在恢复登录…"))
                        Line(I.Refresh, ui("检查登录进度")) { login.retry++ }
                        if (login.pending in setOf("", "input")) Line(I.Close, ui("取消登录"), dangerous = true) {
                            scope.launch { login.cancel() }
                        }
                        Hint(ui("关闭窗口后，主机仍会继续登录。"))
                    }
                    if ((!observing || login.lost) && source.loginAvailable() && login.pending.isEmpty()) {
                        PanelSection(ui("登录方式"), inset = 0.dp)
                        source.rows("methods").forEach { method ->
                            Line(I.Lock, method.str("label"), color = accent) {
                                scope.launch { login.start(method.id) }
                            }
                        }
                        if (source.obj("status").str("status") == "connected")
                            DisconnectActions(login, source, scope)
                    }
                    Line(I.Check, ui("关闭"), click = dismiss)
                }
            }
        }
    }
}

private class LoginChange(val source: Json, val revoke: Boolean)

@Composable
private fun DisconnectActions(login: ServiceLogin, source: Json, scope: CoroutineScope) {
    var pending by remember { mutableStateOf<LoginChange?>(null) }
    Line(I.Close, ui("断开账号"), dangerous = true) { pending = LoginChange(source, false) }
    if (source.optBoolean("supportsRevoke"))
        Line(I.Security, ui("撤销远程授权"), dangerous = true) { pending = LoginChange(source, true) }
    pending?.let { action ->
        val explanation = if (action.revoke) ui("将撤销远程访问权限并断开账号。")
            else ui("将清除此服务保存的登录。运行中的会话可能仍持有已签发的凭据。")
        Confirm(if (action.revoke) ui("撤销远程授权") else ui("断开账号"),
            listOf(login.host.client.host.name, action.source.str("label"), action.source.accountSummary(), explanation)
                .joinToString("\n"), { pending = null }, dangerous = true) {
            scope.launch { login.disconnect(action.source, action.revoke) }
        }
    }
}

@Composable
private fun LoginProgress(login: ServiceLogin, attempt: Json, scope: CoroutineScope) {
    val label = when (attempt.str("state")) {
        "starting" -> ui("正在启动登录…")
        "waiting" -> ui("等待完成登录")
        "finishing" -> ui("正在保存登录…")
        "succeeded" -> ui("登录成功")
        "failed" -> ui("登录未完成，请核对账号状态。")
        "cancelled" -> ui("已取消登录")
        else -> ui("登录已过期")
    }
    Text(label)
    if (attempt.str("state") != "waiting" || login.lost) return
    var live by remember(attempt) { mutableStateOf(attempt.liveChallenge()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(attempt, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (live) {
                live = attempt.liveChallenge()
                if (live) delay(1_000)
            }
        }
    }
    if (!live) {
        Hint(ui("登录已过期"))
        return
    }
    val step = attempt.obj("step")
    if (step.str("message").isNotBlank()) Text(step.str("message"))
    step.rows("actions").forEach { action -> key(action) { ChallengeAction(login, attempt, action) } }
    val prompt = attempt.optJSONObject("prompt") ?: return
    if (!login.canAnswer(prompt.id)) {
        Hint(ui("已提交，请等待主机确认。"))
        return
    }
    var answer by remember(attempt.id, prompt.id) { mutableStateOf("") }
    Text(prompt.str("label"))
    Field(answer, prompt.str("label"), secret = prompt.optBoolean("secret", true)) {
        if (it.length <= 16384) answer = it
    }
    Cta(ui("提交"), answer.isNotEmpty()) {
        val value = answer
        answer = ""
        scope.launch { login.answer(prompt.id, value) }
    }
}

@Composable
private fun ChallengeAction(login: ServiceLogin, attempt: Json, action: Json) {
    val context = LocalContext.current
    val value: String
    val copy: String
    fun current() = login.current && login.snapshot === attempt && attempt.liveChallenge() && !login.lost
    when (action.str("type")) {
        "open_url" -> {
            value = action.str("url")
            val uri = loginUrl(value) ?: return
            val destination = uri.scheme + "://" + uri.rawAuthority
            Line(I.OpenInNew, action.str("label", ui("打开登录页")), destination, unlimitedSubtitle = true) {
                if (current()) runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(value)).addCategory(Intent.CATEGORY_BROWSABLE)
                    context.startActivity(intent)
                }.onFailure { login.notice = ui("无法打开登录页，请复制链接。") }
            }
            copy = ui("复制链接")
        }
        "show_code" -> {
            value = action.str("code")
            Hint(action.str("instruction"))
            Text(value)
            copy = ui("复制验证码")
        }
        "copy_command" -> {
            value = action.str("command")
            Hint(action.str("label"))
            Text(value)
            copy = ui("复制命令")
        }
        else -> return
    }
    Line(I.ContentCopy, copy, color = accent) {
        if (current()) login.notice = runCatching {
            val clip = ClipData.newPlainText("Paseo", value)
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
            checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
            ui("已复制。分享后请清空剪贴板。")
        }.getOrDefault(ui("复制失败"))
    }
}
