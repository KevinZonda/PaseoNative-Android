package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str

data class Entry(
    val id: String,
    val item: Json,
    val turn: String,
    val seq: Long,
    val text: String = if (item.isNull("text")) "" else item.getString("text"),
) {
    val type = item.str("type")
    val callId = item.str("callId", item.str("toolCallId"))
}

internal fun Json.pluginRowId(): String? {
    if (str("type") != "plugin") return null
    val plugin = str("pluginId")
    val id = str("id")
    if (plugin.isBlank() || id.isBlank()) return null
    return "plugin:${plugin.length}:$plugin:$id"
}
