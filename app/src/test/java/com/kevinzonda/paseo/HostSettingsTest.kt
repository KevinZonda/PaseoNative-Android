package com.kevinzonda.paseo

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class HostSettingsTest {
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
