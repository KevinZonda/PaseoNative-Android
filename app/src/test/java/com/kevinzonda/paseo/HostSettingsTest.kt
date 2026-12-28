package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.feature.host.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class HostSettingsTest {
    @Test fun toolToggleKeepsUnsavedInstructionsUntilTheirOwnSave() {
        val name = "appendSystemPrompt"
        val before = json(name to "original")
        val drafts = HostInstructionDrafts()
        drafts.edit(name, before, "original", "line one\nline two")
        val toggle = json("tools" to json("enabled" to false))
        val updated = Json(before.toString()).put("tools", toggle.obj("tools"))
        drafts.accept(updated, toggle)
        val draft = checkNotNull(drafts[name])
        assertEquals("line one\nline two", draft.text)
        val patch = json(name to draft.text)
        assertTrue(matchesHostPatch(draft.before, updated, patch))
        drafts.accept(updated.put(name, draft.text), patch)
        assertNull(drafts[name])
    }

    @Test fun unrelatedSaveDoesNotHideConcurrentInstructionChange() {
        val name = "resumePrompt"
        val drafts = HostInstructionDrafts()
        drafts.edit(name, Json(), "Resume working.", "local")
        val current = json(name to "other device", "resumeOnStartup" to false)
        drafts.accept(current, json("resumeOnStartup" to false))
        assertEquals("local", drafts[name]?.text)
        drafts.edit(name, current, "other device", "local again")
        val draft = checkNotNull(drafts[name])
        assertFalse(matchesHostPatch(draft.before, current, json(name to draft.text)))
        drafts.accept(current)
        assertNull(drafts[name])
    }

    @Test fun blankInstructionEditSurvivesOtherFieldsAndStaysLocalToSheet() {
        val name = "appendSystemPrompt"
        val drafts = HostInstructionDrafts()
        val config = json(name to "original", "resumePrompt" to "resume")
        drafts.edit(name, config, "original", "")
        drafts.edit("resumePrompt", config, "resume", "new")
        drafts.accept(Json(config.toString()).put("resumePrompt", "new"), json("resumePrompt" to "new"))
        assertEquals("", drafts[name]?.text)
        assertNull(drafts["resumePrompt"])
        assertNull(HostInstructionDrafts()[name])
        drafts.edit(name, config, "original", "original")
        assertNull(drafts[name])
    }

    @Test fun hostPermissionsAndCapabilitiesAreSeparate() {
        val info = json("features" to json("daemonStatusRpc" to true))
        assertTrue(WorkerAction.Restart.supported(info))
        assertFalse(WorkerAction.CloseTerminals.supported(info))
        assertFalse(WorkerAction.Update.supported(info))
        info.obj("features").put("daemonSelfUpdate", true).put("terminalsSurviveRestart", true)
        assertTrue(WorkerAction.Update.supported(info))
        assertTrue(WorkerAction.CloseTerminals.supported(info))
        info.put("desktopManaged", true)
        assertFalse(WorkerAction.Update.supported(info))
        info.put("permissions", JSONArray(listOf("daemon.read")))
        assertFalse(WorkerAction.Restart.supported(info))
        assertTrue(info.hostAllows("daemon.read"))
        assertFalse(info.hostAllows("workspace.write"))
    }

    @Test fun patchChecksOnlyWrittenKeysAndListsAreAtomic() {
        val before = Json("""{"tools":{"groups":{"browser":true,"schedules":false}},"terminalProfiles":[{"id":"p"}]}""")
        val after = Json(before.toString())
        after.obj("tools").obj("groups").put("schedules", true)
        val patch = Json("""{"tools":{"groups":{"browser":false}}}""")
        assertTrue(matchesHostPatch(before, after, patch))
        after.obj("tools").obj("groups").put("browser", false)
        assertFalse(matchesHostPatch(before, after, patch))
        after.rows("terminalProfiles").single().put("name", "edited elsewhere")
        assertFalse(matchesHostPatch(before, after, json("terminalProfiles" to JSONArray())))
    }

    @Test fun previewingAllSkillsDoesNotReplaceTheCustomDraft() {
        val available = listOf("a", "b", "c")
        val choice = SkillChoice(false, setOf("a", "unavailable"))
        val all = choice.copy(all = true)
        assertEquals(available.toSet(), all.effective(available).selected)
        assertEquals(choice, all.copy(all = false).effective(available))
        assertEquals("all", all.effective(available).request().obj("selection").str("mode"))
    }

    @Test fun skillsNeverConfirmRemovalsOnInitialRequest() {
        val status = Json("""{"selection":{"mode":"custom","skills":["a","b"]}}""")
        val draft = status.skillChoice().copy(selected = setOf("b"))
        assertFalse(draft.request().has("confirmedRemovals"))
        val retry = draft.request(listOf("a", "other"))
        assertEquals(listOf("a", "other"), retry.values("confirmedRemovals"))
        assertEquals(listOf("b"), retry.obj("selection").values("skills"))
        val all = SkillChoice(true, setOf("a")).request().obj("selection")
        assertEquals("all", all.str("mode"))
        assertFalse(all.has("skills"))
    }

    @Test fun profileComparisonRespectsListOrderButNotPropertyOrder() {
        val first = JSONArray("""[{"name":"shell","args":["a","b"]}]""")
        val reordered = JSONArray("""[{"args":["a","b"],"name":"shell"}]""")
        assertTrue(sameHostValue(first, reordered))
        reordered.getJSONObject(0).put("args", JSONArray(listOf("b", "a")))
        assertFalse(sameHostValue(first, reordered))
        assertFalse(sameHostValue("false", false))
    }

    @Test fun profilesKeepArgumentBoundariesAndMetadata() {
        val base = Json("""{"id":"p","icon":"a","future":1,"command":"codex"}""")
        val edit = editedProfile(base, "Custom", "bin", listOf("my dir", "", "{{{prompt}}}", "--prompt={{{prompt}}}", "a{{{prompt}}}"))
        assertEquals("p", edit.id)
        assertEquals(1, edit.getInt("future"))
        assertEquals("a", edit.str("icon"))
        assertEquals("codex", base.str("command"))
        assertEquals(listOf("my dir", "", "a"), resolvedProfile(edit, "").values("args"))
        assertEquals(listOf("my dir", "", "a b", "--prompt=a b", "aa b"),
            resolvedProfile(edit, "a b").values("args"))
        assertTrue(hostProfiles(json("terminalProfiles" to JSONArray())).isEmpty())
        val defaults = hostProfiles(Json())
        assertEquals(listOf("claude", "codex", "opencode", "pi"), defaults.map { it.id })
        assertEquals(listOf("--prompt=hello"), resolvedProfile(defaults[2], "hello").values("args"))
    }

    @Test fun requireDifferentWorkerOnSameHostAndCheckUpdateAndCleanup() {
        val before = json("serverId" to "same", "pid" to 2)
        val result = json("serverId" to "same", "pid" to 3, "version" to "new")
        assertFalse(replacementReady(before, before, null, false))
        assertTrue(replacementReady(before, result, "new", false))
        assertThrows(IllegalStateException::class.java) { replacementReady(before, result, "other", false) }
        result.put("terminalCleanupUnconfirmed", JSONArray(listOf(json("pid" to 5))))
        assertThrows(IllegalStateException::class.java) { replacementReady(before, result, null, true) }
        result.put("terminalCleanupUnconfirmed", JSONArray())
        assertTrue(replacementReady(before, result, null, true))
        result.put("serverId", "other")
        assertThrows(IllegalStateException::class.java) { replacementReady(before, result, null, false) }
    }
}
