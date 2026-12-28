package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.canRestoreChat
import com.kevinzonda.paseo.core.protocol.sameDeleteTarget
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.feature.provider.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class LiveAgentOptionsTest {
    private fun host(vararg rights: String) = json(
        "permissions" to JSONArray(rights.toList()),
        "features" to json(
            "agentProfiles" to true, "agentConfigApply" to true, "unarchiveAgent" to true,
            "providerOptionControls" to true,
        ),
    )

    @Test fun capabilitiesAndRightsAreIndependent() {
        val hub = host("hub.execute")
        assertTrue(hub.canRestoreChat())
        assertTrue(hub.canApplyConfig())
        assertFalse(hub.canApplyProfiles())
        assertFalse(hub.workspaceAllows("workspace.write"))
        assertTrue(host("workspace.write", "daemon.read").canApplyProfiles())
        assertFalse(host("daemon.read").canRestoreChat())
        assertFalse(json("features" to Json()).canRestoreChat())
        assertFalse(host().canApplyConfig())
    }

    @Test fun staleArchiveSelectionCannotDeleteRestoredOrRearchivedChat() {
        val target = json("id" to "a", "title" to "Chat", "workspaceId" to "w", "archivedAt" to "then")
        assertTrue(target.sameDeleteTarget(Json(target.toString())))
        assertFalse(target.sameDeleteTarget(target.withSetting("archivedAt", null)))
        assertFalse(target.sameDeleteTarget(target.withSetting("archivedAt", "now")))
        assertFalse(target.sameDeleteTarget(target.withSetting("workspaceId", "other")))
        assertFalse(target.sameDeleteTarget(target.withSetting("title", "Renamed")))
        assertFalse(target.sameDeleteTarget(Json()))
    }

    @Test fun legacyFeaturesConvertChoicesAndSendExpectedProvider() {
        val options = JSONArray().put(json("id" to "quiet", "label" to "Quiet"))
        val feature = json("type" to "select", "id" to "sound", "options" to options, "value" to "quiet")
        val item = liveControls(json("features" to JSONArray().put(feature))).single()
        assertEquals("quiet", item.field.rows("choices").single().str("value"))
        assertEquals("quiet", item.value)
        val info = host("workspace.write").put("features", Json())
        val (type, args) = liveOptionRequest(info, "chat", "codex", item, "quiet")
        assertEquals("set_agent_feature_request", type)
        assertEquals("sound", args.str("featureId"))
        assertEquals("quiet", args.str("value"))
        assertEquals("chat", args.str("agentId"))
        assertEquals("codex", args.str("expectedProvider"))
        assertTrue(runCatching { liveOptionRequest(info, "chat", "codex", item, "unknown") }.isFailure)
        assertTrue(runCatching { liveOptionRequest(host(), "chat", "codex", item, "quiet") }.isFailure)
    }

    @Test fun modernControlAppliesOnlyItsOwnKeyAndKeepsExplicitFalse() {
        val control = json("type" to "toggle", "key" to "fast", "defaultValue" to false)
        val a = json("controls" to JSONArray().put(control), "options" to json("fast" to true, "other" to 4))
        val item = liveControls(a).single()
        assertEquals(true, item.value)
        val (type, args) = liveOptionRequest(host("hub.execute"), "a", "claude", item, false)
        assertEquals("agent.config.apply.request", type)
        assertEquals("claude", args.str("expectedProvider"))
        assertEquals(1, args.obj("config").obj("options").length())
        assertFalse(args.obj("config").obj("options").getBoolean("fast"))
    }

    @Test fun liveProfileOmitsCreationOnlyFieldsAndUnsupportedModes() {
        val profile = json(
            "provider" to "codex", "model" to " gpt ", "modeId" to "ask",
            "systemPrompt" to "private", "thinkingOptionId" to "  ", "featureValues" to json("fast" to true),
        )
        val config = profile.liveProfilePatch(emptyList())
        assertEquals(2, config.length())
        assertEquals("gpt", config.str("modelId"))
        assertTrue(config.obj("options").getBoolean("fast"))
        assertFalse(config.has("systemPrompt"))
        assertFalse(config.has("modeId"))
        assertEquals("ask", profile.liveProfilePatch(listOf(json("id" to "ask"))).str("modeId"))
    }

    @Test fun rejectWrongAgentOrDeclinedChangeEvenWhenNoErrorIsReturned() {
        val reply = json("accepted" to true, "agentId" to "a")
        reply.checkConfigReply("a")
        assertTrue(runCatching { reply.checkConfigReply("b") }.isFailure)
        assertTrue(runCatching { reply.put("accepted", false).checkConfigReply("a") }.isFailure)
    }

    @Test fun legacyConfigResetsUseTheControlDefaultOrRejectAnUnknownReset() {
        val patch = json("options" to json("fast" to Json.NULL, "sound" to Json.NULL))
        val controls = listOf(
            LiveControl(json("type" to "toggle", "key" to "fast"), true),
            LiveControl(json("type" to "select", "key" to "sound", "defaultValue" to "quiet"), "loud"),
        )
        val result = patch.forAgentHost(Json(), controls)
        assertFalse(result.has("options"))
        assertFalse(result.obj("featureValues").getBoolean("fast"))
        assertEquals("quiet", result.obj("featureValues").str("sound"))
        assertTrue(runCatching { patch.forAgentHost(Json(), emptyList()) }.isFailure)
        assertSame(patch, patch.forAgentHost(host("workspace.write"), controls))
    }
}
