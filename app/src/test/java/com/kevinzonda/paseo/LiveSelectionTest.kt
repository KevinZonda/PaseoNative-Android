package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.composer.ComposerModel
import com.kevinzonda.paseo.feature.provider.checkConfigReply
import com.kevinzonda.paseo.feature.provider.liveSelectionRequest
import com.kevinzonda.paseo.feature.provider.matchesLiveAgent
import com.kevinzonda.paseo.feature.provider.withSetting
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class LiveSelectionTest {
    private val host = json(
        "features" to json("agentConfigApply" to true),
        "permissions" to JSONArray().put("workspace.write"),
    )
    private val agent = json(
        "id" to "chat", "provider" to "codex", "model" to "initial",
        "currentModeId" to "read", "thinkingOptionId" to "high",
    )
    private fun choices(vararg ids: String) = JSONArray(ids.map { json("id" to it) })
    private val provider = json(
        "modes" to choices("read", "ask"),
        "models" to JSONArray()
            .put(json("id" to "initial", "thinkingOptions" to choices("low", "high")))
            .put(json("id" to "compatible", "thinkingOptions" to choices("high")))
            .put(json("id" to "limited", "thinkingOptions" to choices("low")))
            .put(json("id" to "unknown"))
            .put(json("id" to "incomplete", "thinkingOptions" to JSONArray().put(Json())))
            .put(json("id" to "blocked", "isSelectable" to false)),
    )
    private val model = ComposerModel(agent, provider)

    @Test fun writeAndHubClientsApplyOneGuardedBundleForIncompatibleEffort() {
        for (permission in listOf("workspace.write", "hub.execute")) {
            val info = host.withSetting("permissions", JSONArray().put(permission))
            val (type, args) = model.liveSelectionRequest(info, "model", "limited")
            assertEquals("agent.config.apply.request", type)
            assertEquals("chat", args.str("agentId"))
            assertEquals("codex", args.str("expectedProvider"))
            assertFalse(args.has("modelId"))
            val patch = args.obj("config")
            assertEquals("limited", patch.str("modelId"))
            assertEquals(Json.NULL, patch.get("thinkingOptionId"))
            assertEquals(2, patch.length())
        }
    }

    @Test fun keepSupportedEffortAndAvoidGuessingWhenModelDetailsAreMissing() {
        for (name in listOf("compatible", "unknown", "incomplete")) {
            val patch = model.liveSelectionRequest(host, "model", name).second.obj("config")
            assertEquals(name, patch.str("modelId"))
            assertFalse(patch.has("thinkingOptionId"))
        }
        val implicit = agent.withSetting("thinkingOptionId", null).put("effectiveThinkingOptionId", "high")
        val result = ComposerModel(implicit, provider).liveSelectionRequest(host, "model", "limited")
        assertFalse(result.second.obj("config").has("thinkingOptionId"))
    }

    @Test fun modernChangesApplyOnlyTheirFieldAndLegacyRequestsUseTheirExactShape() {
        val fields = listOf(
            Triple("model", "limited", "modelId"),
            Triple("mode", "ask", "modeId"),
            Triple("thinking", "low", "thinkingOptionId"),
        )
        for ((tab, value, field) in fields) {
            if (tab != "model") {
                val (type, args) = model.liveSelectionRequest(host, tab, value)
                assertEquals("agent.config.apply.request", type)
                assertEquals(value, args.obj("config").str(field))
                assertEquals(1, args.obj("config").length())
            }
            val (legacy, args) = model.liveSelectionRequest(Json(), tab, value)
            assertEquals("set_agent_${tab}_request", legacy)
            assertEquals("codex", args.str("expectedProvider"))
            assertEquals("chat", args.str("agentId"))
            assertEquals(value, args.str(field))
            assertEquals(3, args.length())
        }
    }

    @Test fun rejectStaleTargetsUnavailableChoicesAndReadOnlyHosts() {
        assertTrue(model.matchesLiveAgent(Json(agent.toString())))
        for (field in listOf("id", "model", "currentModeId", "provider", "archivedAt", "thinkingOptionId")) {
            assertFalse(model.matchesLiveAgent(agent.withSetting(field, "different")))
        }
        val staged = ComposerModel(agent, provider, json("provider" to "another"))
        assertFalse(staged.matchesLiveAgent(agent))
        for (option in listOf("blocked", "missing", "")) {
            assertTrue(runCatching { model.liveSelectionRequest(host, "model", option) }.isFailure)
        }
        for (info in listOf(host, Json())) {
            val readOnly = info.withSetting("permissions", JSONArray().put("workspace.read"))
            assertTrue(runCatching { model.liveSelectionRequest(readOnly, "mode", "ask") }.isFailure)
        }
    }

    @Test fun rejectAmbiguousAcknowledgements() {
        val reply = json("agentId" to "chat", "accepted" to "true")
        assertTrue(runCatching { reply.checkConfigReply("chat") }.isFailure)
        reply.put("accepted", true).put("error", "provider changed")
        assertTrue(runCatching { reply.checkConfigReply("chat") }.isFailure)
    }
}
