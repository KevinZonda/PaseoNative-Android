package com.kevinzonda.paseo.feature.host

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun HubManualRun(close: () -> Unit) {
    Sheet(ui("运行 Hub 任务"), close) {
        // Never populate this from daemon status. Credentials are scoped to the chosen origin.
        var address by remember { mutableStateOf("https://hub.paseo.sh") }
        var selected by remember { mutableStateOf<String?>(null) }
        val origin = selected
        if (origin == null) {
            val target = hubApiOrigin(address)
            Hint(ui("手机将直接连接所选 Hub。请先核对地址，再输入 API 密钥。"), Modifier.padding(12.dp))
            Field(address, ui("Hub 地址")) { address = it }
            if (target == null)
                Hint(ui("请输入不含路径的 HTTPS 地址。仅本机回环地址可使用 HTTP。"), Modifier.padding(12.dp))
            else Line(I.Cloud, ui("使用此 Hub"), target, unlimitedSubtitle = true) { selected = target }
        } else {
            key(origin) { HubRunForm(origin) { selected = null } }
        }
    }
}

@Composable
private fun HubRunForm(origin: String, change: () -> Unit) {
    val scope = rememberCoroutineScope()
    var apiKey by remember { mutableStateOf("") }
    var triggers by remember(apiKey) { mutableStateOf<List<String>?>(null) }
    var trigger by remember { mutableStateOf("") }
    var project by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    // Keep the same delivery key across retries, including an ambiguous network failure.
    val run = remember(trigger.trim(), project.trim(), input, generation) {
        HubInvocation(trigger.trim(), project.trim(), input)
    }
    var receipt by remember(run) { mutableStateOf<HubReceipt?>(null) }
    var error by remember(apiKey, run) { mutableStateOf("") }
    val credential = apiKey.trim()
    val canRequest = !busy && validHubKey(credential)

    fun submit(dispatch: Boolean) {
        if (!canRequest || busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                if (dispatch) {
                    receipt = requestHub(hubApiRequest(origin, credential, run), run::receipt)
                } else {
                    triggers = requestHub(hubApiRequest(origin, credential)) { it.enabledHubTriggers() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Avoid displaying server-supplied text that might echo a credential.
                error = when {
                    e is HubHttpFailure && e.status in listOf(401, 403) -> ui("请检查该 Hub 的 API 密钥和权限。")
                    e is HubHttpFailure && dispatch && e.status in listOf(404, 422) ->
                        ui("请核对项目、触发器名称、manual.run 配置和输入参数。")
                    e is HubHttpFailure -> ui("Hub 请求失败（HTTP {0}）", e.status)
                    dispatch -> ui("未能确认运行结果。保持输入不变重试会沿用同一提交标识。")
                    else -> ui("无法读取 Hub 触发器，请检查地址和网络。")
                }
            } finally {
                busy = false
            }
        }
    }

    Line(I.Cloud, ui("更换 Hub 并清空密钥"), origin, unlimitedSubtitle = true) { if (!busy) change() }
    Field(apiKey, ui("Hub API 密钥"), secret = true) { if (!busy) apiKey = it }
    Hint(ui("密钥仅用于此次操作，关闭页面后清除。"), Modifier.padding(12.dp))
    if (canRequest) {
        Line(I.List, ui("读取已启用的触发器"), origin) { submit(false) }
    }
    triggers?.let { names ->
        if (names.isEmpty()) Hint(ui("没有已启用的触发器"), Modifier.padding(12.dp))
        else Panel {
            ChoiceGroup {
                names.forEach { name ->
                    ChoiceRow(name, name == trigger.trim()) { if (!busy) trigger = name }
                }
            }
        }
    }
    Section(ui("手动触发工作流"))
    Field(trigger, ui("触发器名称")) { if (!busy) trigger = it }
    Hint(ui("也可直接输入名称。仅支持配置了 manual.run 的触发器。"), Modifier.padding(12.dp))
    Field(project, ui("项目标识（默认 default）")) { if (!busy) project = it }
    Spacer(Modifier.height(8.dp))
    Field(input, ui("参数和提示词（可选）"), multi = true) { if (!busy) input = it }
    Hint(ui("参数按 name=value 格式写在提示词前，用空格分隔。"), Modifier.padding(12.dp))
    if (error.isNotBlank()) Text(error, Modifier.padding(12.dp), color = palette.error)
    val result = receipt
    when {
        busy -> BusyLine(Modifier.fillMaxWidth())
        result != null -> {
            SelectionContainer {
                Line(I.TaskAlt, ui("Hub 已接收任务"), listOf(result.name, result.status, result.id).joinToString("\n"),
                    unlimitedSubtitle = true)
            }
            Line(I.Add, ui("准备新任务")) { generation++ }
        }
        else -> Cta(ui("运行 Hub 任务"), canRequest && validTriggerName(run.trigger)) { confirming = true }
    }
    if (confirming) {
        val detail = listOf(origin, run.project.ifBlank { "default" } + " / " + run.trigger, input.take(300))
        Confirm(ui("确认运行 Hub 任务？"), detail.joinToString("\n"), { confirming = false }) { submit(true) }
    }
}
