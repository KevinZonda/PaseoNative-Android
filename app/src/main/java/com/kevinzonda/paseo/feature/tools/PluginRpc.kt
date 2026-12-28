package com.kevinzonda.paseo.feature.tools

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.b64
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.PluginInvocation
import com.kevinzonda.paseo.core.protocol.invokePlugin
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.StreamDisclosure
import com.kevinzonda.paseo.feature.chat.TranscriptDetails
import com.kevinzonda.paseo.feature.chat.TranscriptSelection
import com.kevinzonda.paseo.feature.files.sizeLabel
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.LocalPageActive
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun String.clipped(limit: Int) = if (length <= limit) this else take(limit) + "…"

internal fun pluginPreview(value: Any?): String = when (value) {
    is ByteArray -> {
        val prefix = value.copyOf(minOf(192, value.size)).b64()
        "${sizeLabel(value.size.toLong())}  Base64\n$prefix" + if (value.size > 192) "…" else ""
    }
    is String -> Json.quote(value.clipped(2048)).clipped(2048)
    else -> value.toString().clipped(2048)
}

internal fun pluginTimelineTitle(item: Json): String {
    val data = item.opt("data")
    return when (data) {
        is Json -> data.str("title", data.str("message"))
        is String -> data
        else -> ""
    }.ifBlank { ui("插件消息 ") + item.str("pluginId") }.clipped(200)
}

@Composable
internal fun PluginTimelineRow(item: Json, pin: (Boolean) -> Unit) {
    var expanded by rememberSaveable(item.str("pluginId"), item.id) { mutableStateOf(false) }
    val detail = listOf(item.str("pluginId"), item.str("kind"), item.str("version").let { if (it.isEmpty()) "" else "v$it" })
        .filter(String::isNotBlank).joinToString("  ")
    StreamDisclosure(I.Extension, pluginTimelineTitle(item), expanded, { expanded = !expanded }, detail = detail)
    TranscriptDetails(expanded, pin) {
        val body = remember(item) { pluginPreview(item.opt("data")) }
        TranscriptSelection { Hint(body) }
    }
}

private class PluginSubscription(val method: String, val input: Any)

@Composable
internal fun PluginRpc(m: PaseoModel, pluginId: String) {
    val client = m.daemon ?: return
    var expanded by remember { mutableStateOf(false) }
    LinkButton({ expanded = !expanded }) {
        Text(if (expanded) ui("收起插件 RPC") else ui("调用与订阅插件 RPC"))
    }
    if (!expanded) return
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var method by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("{}") }
    var binary by remember { mutableStateOf(false) }
    var watching by remember { mutableStateOf<PluginSubscription?>(null) }
    var invoking by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<PluginInvocation?>(null) }
    var status by remember { mutableStateOf("") }
    var recent by remember { mutableStateOf(emptyList<String>()) }
    val busy = watching != null || invoking
    val ready = !busy && method.isNotBlank() && m.daemon === client
    fun parse(): Any? = try {
        if (binary) input.trim().bytes64() else pluginJsonValue(input)
    } catch (_: Exception) {
        status = if (binary) ui("请输入有效的 Base64 数据") else ui("请输入有效的 JSON 参数")
        null
    }

    Hint(ui("请按插件文档填写方法和参数。订阅只接受 JSON，显示最近 10 条事件预览。"))
    Field(method, ui("插件方法")) { if (!busy) method = it.trim() }
    Field(input, if (binary) "Base64" else "JSON", multi = true) { if (!busy) input = it }
    if (!busy) {
        Line(I.Code, ui("二进制参数（Base64）"), end = {
            Toggle(ui("二进制参数（Base64）"), binary) { binary = it }
        })
        LinkButton({
            val value = parse() ?: return@LinkButton
            confirmation = PluginInvocation(pluginId, method, value)
        }, enabled = ready) { Text(ui("调用一次")) }
    }
    if (!binary && !invoking) {
        Cta(if (watching == null) ui("开始订阅") else ui("停止订阅"), ready || watching != null) {
            if (watching == null) {
                val value = parse() ?: return@Cta
                status = ""
                recent = emptyList()
                watching = PluginSubscription(method, value)
            } else {
                watching = null
                status = ui("订阅已停止")
            }
        }
    }
    if (status.isNotBlank()) Hint(status)
    if (recent.isNotEmpty()) SelectionContainer { Hint(recent.joinToString("\n\n")) }

    confirmation?.let { call ->
        Confirm(ui("调用插件方法？"), ui("{0}  {1} / {2}\n此操作可能修改主机上的数据。", m.active?.name, call.pluginId, call.method),
            { confirmation = null }, ui("调用一次")) {
            if (!ready || m.daemon !== client) return@Confirm
            invoking = true
            status = ui("正在调用插件…")
            recent = emptyList()
            scope.launch {
                try {
                    recent = listOf(pluginPreview(client.invokePlugin(call)))
                    status = ui("返回值预览")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status = e.message ?: ui("插件调用失败")
                } finally {
                    invoking = false
                }
            }
        }
    }

    val request = watching ?: return
    if (!LocalPageActive.current) return
    LaunchedEffect(lifecycle, client, request) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (watching !== request || m.daemon !== client) return@repeatOnLifecycle
            status = ui("正在订阅…")
            try {
                client.pluginStreams.watch(pluginId, request.method, request.input,
                    onOpen = { status = ui("已订阅，等待插件事件") }
                ) { value ->
                    status = ui("插件事件（最新在前）")
                    recent = listOf(pluginPreview(value)) + recent.take(9)
                }
                status = ui("订阅已停止")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = e.message ?: ui("插件订阅失败")
            }
            watching = null
        }
    }
}
