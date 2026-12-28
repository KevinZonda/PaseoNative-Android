package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json

internal suspend fun Daemon.renameAgent(agentId: String, title: String, timeout: Long = 30_000) {
    rpc("update_agent_request", json("agentId" to agentId, "name" to title), timeout)
}

internal suspend fun Daemon.archiveAgent(agentId: String) {
    rpc("archive_agent_request", json("agentId" to agentId), timeout = 90000)
}

internal suspend fun Daemon.refreshAgent(agentId: String) {
    rpc("refresh_agent_request", json("agentId" to agentId), timeout = 90_000)
}

internal suspend fun Daemon.rewindConversation(agentId: String, messageId: String) {
    rpc("agent.rewind.request", json(
        "agentId" to agentId, "messageId" to messageId, "mode" to "conversation",
    ), timeout = 90_000)
}

internal suspend fun Daemon.cancelAgent(agentId: String): Json =
    rpc("cancel_agent_request", json("agentId" to agentId), timeout = 90_000).optJSONObject("agent") ?: Json()
