package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.controlChoice
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui

/** Owned by one conversation. A withdraw may finish after its sheet or chat has gone away. */
internal class QueueDraft(initial: String, val files: MutableList<PendingFile>) {
    // The retry ID and queue preference belong to the draft across page or pane changes.
    val delivery = ComposerDelivery()
    val outbox = MessageOutbox()
    val sentDocuments by lazy { SentDocuments() }
    var preferQueue by mutableStateOf(false)
    var editor by mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
    var staged by mutableStateOf<Json?>(null)
    var withdrawing by mutableStateOf(false)
    var annotated by mutableStateOf(false)
    var restored by mutableStateOf(false)
    var recovered by mutableStateOf<Json?>(null)
        private set

    fun attachAnnotation(photo: PendingFile.Photo) {
        check(!withdrawing) { ui("正在处理上一条消息") }
        check(files.size < FILE_LIMIT) { ui("已达 {0} 个附件上限", FILE_LIMIT) }
        photo.checkFits(files)
        files.add(photo)
        annotated = true
    }

    fun empty() = editor.text.isEmpty() && files.isEmpty() && staged == null

    fun receive(reply: Json, agent: String, message: String) {
        check(reply.str("agentId") == agent && reply.str("messageId") == message) { ui("队列响应不匹配") }
        check(reply.opt("withdrawn") == true) { ui("消息已开始发送或已不在队列中，草稿未更改") }
        val item = reply.obj("item")
        check(item.id == message && item.opt("text") is String) { ui("主机未返回可编辑的消息") }
        recovered = item
        restore()
    }

    // Input from another window or keyboard may have arrived during the request.
    fun restore() {
        val item = recovered ?: return
        if (!empty()) return
        val text = item.getString("text")
        editor = TextFieldValue(text, TextRange(text.length))
        files.addAll(item.rows("attachments").map { PendingFile.Remote(it) })
        staged = item.optJSONObject("providerSwitch")
        recovered = null
        preferQueue = true
        restored = true
    }
}

internal fun Json.canSwitchTo() =
    str("provider").isNotBlank() && optBoolean("enabled", true) && str("status") == "ready"

internal fun Json.withSwitchSetting(tab: String, id: String): Json =
    Json(toString()).apply {
        when (tab) {
            "mode" -> put("modeId", id)
            "thinking" -> put("thinkingOptionId", id)
            "model" -> {
                put("model", id)
                remove("thinkingOptionId")
            }
        }
    }

/** Switches and ordinary sends are distinct RPCs. Only a queue request can set behavior on a switch. */
internal fun composerRequest(fields: Json, features: Json, behavior: String, staged: Json?): String {
    if (behavior == "steer") {
        check(staged == null && features.opt("agentActiveTurnBehaviors") == true) { ui("主机不支持追加") }
    }
    if (behavior == "queue") {
        check(features.opt("agentMessageQueue") == true) { ui("主机不支持消息排队，请等待当前任务结束") }
    }
    if (staged == null || behavior == "queue") fields.put("activeTurnBehavior", behavior)
    if (staged == null) return "send_agent_message_request"
    check(features.opt("providerSwitching") == true) { ui("主机不支持切换提供方，请取消切换或更新主机") }
    check(staged.str("provider").isNotBlank()) { ui("请选择提供方") }
    for (field in listOf("provider", "model", "modeId", "thinkingOptionId")) {
        if (staged.has(field)) fields.put(field, staged.get(field))
    }
    val edits = if (features.optBoolean("providerOptionControls")) staged.controlChoice(staged) else null
    val options = edits ?: staged.optJSONObject("providerOptions")
    fields.put("providerOptions", options?.takeIf { it.length() > 0 })
    return "agent.provider.switch.request"
}
