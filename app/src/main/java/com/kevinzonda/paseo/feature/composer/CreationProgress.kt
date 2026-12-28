package com.kevinzonda.paseo.feature.composer

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.problem
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow

internal class RequestTimeout(type: String) : IOException(ui("请求超时 {0}", type))

/** Each draft owns one operation at a time. Never match on the workspace or title alone. */
internal class CreationProgress(val kind: String, val key: String) {
    val latest = MutableStateFlow<Json?>(null)
    private var revision = -1L
    val phase = MutableStateFlow("accepted")

    @Synchronized
    fun update(snapshot: Json): Boolean {
        if (snapshot.str("kind") != kind || snapshot.str("idempotencyKey") != key) return false
        val next = snapshot.optLong("revision", -1)
        if (next < revision || next < 0) return false
        revision = next
        phase.value = snapshot.str("phase")
        latest.value = snapshot
        return true
    }

    fun completed(snapshot: Json): Json? {
        if (!update(snapshot) || phase.value != "completed" || snapshot.optBoolean("outcomeUnknown") ||
            snapshot.problem() != null) return null
        val result = snapshot.optJSONObject(kind) ?: return null
        val id = snapshot.str(kind + "Id")
        return result.takeIf { id.isNotBlank() && it.id == id }
    }

    fun label(state: String) = when (state) {
        "agent_ready", "prompt_started", "workspace_ready", "completed" -> ui("正在打开会话…")
        else -> if (kind == "workspace") ui("正在创建工作区…") else ui("正在创建会话…")
    }
}
