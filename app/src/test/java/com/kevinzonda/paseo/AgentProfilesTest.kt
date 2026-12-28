package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.provider.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class AgentProfilesTest {
    private val profile = json(
        "id" to "work", "name" to "工作", "provider" to "custom",
        "model" to "my-model", "modeId" to "review", "thinkingOptionId" to "high",
        "options" to json("speed" to "fast"), "systemPrompt" to "  审查工作  ",
        "icon" to "code", "extra" to true,
    )
    private val another = json("id" to "p2", "name" to "测试", "provider" to "test")
    private val config = json("agentProfiles" to JSONArray(listOf(profile, another)), "tools" to Json())

    @Test fun rebaseProfileEditsAndPreserveOtherSettings() {
        val edited = profile.withSetting("name", "工作 2")
        val patch = profilePatch(config, profile, edited)
        assertFalse(patch.has("tools"))
        assertEquals(another.toString(), patch.rows("agentProfiles").last().toString())
        assertTrue(patch.rows("agentProfiles").first().getBoolean("extra"))
        assertEquals("工作", profile.str("name"))
        val deleted = profilePatch(patch, edited, null)
        assertEquals(listOf("p2"), deleted.rows("agentProfiles").map { it.id })
        assertEquals(listOf("p2", "work"), profilePatch(deleted, null, profile).rows("agentProfiles").map { it.id })
        assertThrows(IllegalStateException::class.java) { profilePatch(patch, profile, null) }
        assertThrows(IllegalStateException::class.java) { profilePatch(deleted, profile, edited) }
        assertThrows(IllegalStateException::class.java) { profilePatch(config, null, profile) }
    }

    @Test fun profileLaunchIsHostScopedAndDoesNotReplaceTheMessage() {
        val before = json("prompt" to "test", "cwd" to "/work")
        val draft = before.withDraftProfile(profile, "A")
        assertEquals("test", draft.str("prompt"))
        assertEquals("review", draft.str("mode"))
        assertEquals("high", draft.str("thinking"))
        assertFalse(before.has("profileHost"))
        val launch = json("provider" to "custom")
        assertThrows(IllegalStateException::class.java) { launch.addProfileToLaunch(draft, "B") }
        assertThrows(IllegalStateException::class.java) { Json().addProfileToLaunch(draft, "A") }
        launch.addProfileToLaunch(draft, "A")
        assertEquals("审查工作", launch.str("systemPrompt"))
        assertEquals("fast", launch.obj("providerOptions").str("speed"))
        assertFalse(launch.has("notes"))
        val cleared = draft.withDraftProfile(null, "A")
        assertFalse(cleared.has("profileOptions"))
        assertFalse(cleared.has("profilePrompt"))
        assertFalse(cleared.has("profileHost"))
        assertFalse(profile.changeProfileProvider("other").has("options"))
        assertEquals("test", cleared.str("prompt"))
    }

    @Test fun explicitlyClearPromptAndProviderOptionsWithoutLosingUnknownFields() {
        val cleared = profile.changeProfileProvider("other").withSetting("systemPrompt", null).profileForSave()
        assertEquals("", cleared.getString("systemPrompt"))
        assertEquals(0, cleared.getJSONObject("options").length())
        assertEquals("code", cleared.str("icon"))
        assertTrue(cleared.optBoolean("extra"))
        val legacy = json("featureValues" to json("fast" to true)).profileForSave()
        assertTrue(legacy.obj("options").getBoolean("fast"))
        assertFalse(legacy.has("featureValues"))
        assertThrows(IllegalStateException::class.java) {
            profilePatch(json("agentProfiles" to JSONArray(listOf("invalid"))), null, profile)
        }
    }

    @Test fun defaultProviderIsAlreadySelectedEvenBeforeTheDraftStoresItsId() {
        val first = json("provider" to "first")
        val second = json("provider" to "custom")
        val available = listOf(first, second)
        val draft = json("mode" to "review", "model" to "m", "thinking" to "high")
        assertSame(first, draft.draftProvider(available))
        assertSame(second, draft.withDraftProfile(profile, "A").draftProvider(available))
        assertNull(draft.withDraftProfile(profile, "A").draftProvider(listOf(first)))
        assertNull(draft.draftProvider(emptyList()))
    }

    @Test fun unattendedConfirmationChecksTheTargetProvidersEffectiveModeBeforeApplying() {
        val provider = json("provider" to "custom", "defaultModeId" to "auto",
            "modes" to JSONArray(listOf(json("id" to "review"), json("id" to "auto", "isUnattended" to true))))
        val available = listOf(json("provider" to "other"), provider)
        val before = json("provider" to "other", "mode" to "review", "prompt" to "message")
        val candidate = before.withDraftProfile(profile.withSetting("modeId", " auto "), "A")
        assertEquals("auto", candidate.unattendedDraftMode(candidate.draftProvider(available))?.id)
        assertEquals("auto", before.withDraftProfile(profile.withSetting("modeId", null), "A")
            .unattendedDraftMode(provider)?.id)
        assertNull(before.withDraftProfile(profile, "A").unattendedDraftMode(provider))
        assertEquals("other", before.str("provider"))
        assertEquals("review", before.str("mode"))
        assertFalse(before.has("profileHost"))
    }

    @Test fun noFallbackOnMissingModeOrHostAndOrderPreservesUnpickedModels() {
        val draft = json("provider" to "custom", "mode" to "read-only", "profileHost" to "A")
        val provider = json("provider" to "custom", "models" to JSONArray(listOf("x", "y", "z").map { json("id" to it) }),
            "shownModels" to JSONArray(listOf("z", "gone")))
        assertEquals(listOf("z", "x", "y"), provider.orderedModels().map { it.id })
        assertNotNull(profileUnavailable(draft, provider, "A"))
        provider.put("modes", JSONArray(listOf(json("id" to "read-only"))))
        assertNull(profileUnavailable(draft, provider, "A"))
        assertNotNull(profileUnavailable(draft, provider, "B"))
        assertNotNull(profileUnavailable(draft, null, "A"))
    }

    @Test fun featureAndPermissionChecks() {
        val info = json("features" to json("agentProfiles" to true), "permissions" to JSONArray(listOf("daemon.read")))
        assertFalse(info.supportsAgentProfiles())
        info.obj("features").put("agentConfigApply", true)
        assertTrue(info.supportsAgentProfiles())
        assertTrue(info.agentSettingsPermission("daemon.read"))
        assertFalse(info.agentSettingsPermission("daemon.manage"))
        assertTrue(Json().agentSettingsPermission("daemon.read"))
    }

    @Test fun providerPatchIsNarrowAndVisibleFieldsRespectDefaults() {
        val original = json("enabled" to true, "env" to json("A" to "B"))
        val cfg = json("providers" to json("custom" to original))
        val patch = cfg.providerPatch("custom", original, json("enabled" to false))
        assertFalse(patch.obj("providers").obj("custom").has("env"))
        assertThrows(IllegalStateException::class.java) { cfg.providerPatch("custom", null, Json()) }
        assertThrows(IllegalArgumentException::class.java) { cfg.providerPatch("bad.id", null, Json()) }
        val fields = listOf(json("key" to "login", "default" to "token"),
            json("key" to "password", "type" to "secret",
                "visibleWhen" to json("key" to "login", "equals" to JSONArray(listOf("token", "key")))))
        assertEquals(2, visibleProviderFields(fields, Json()).size)
        assertEquals(1, visibleProviderFields(fields, json("login" to "other")).size)
    }
}
