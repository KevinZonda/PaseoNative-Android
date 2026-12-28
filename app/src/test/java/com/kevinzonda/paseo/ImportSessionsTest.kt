package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ImportSessionsTest {
    private val workspace = json("id" to "work2", "workspaceDirectory" to "/data/source")

    private fun entry(provider: String, path: String, time: String = "2026-09-26T08:01:00.000Z") =
        json("providerId" to provider, "providerHandleId" to "session", "cwd" to path,
            "lastActivityAt" to time)

    @Test fun pagesUsePerProviderLimitsAndTrimOptionalFields() {
        assertEquals(listOf(15, 45, 90, 200), generateSequence(15, ::nextImportLimit).toList())
        val fields = recentSessionFields("codex", null, "  ", 45)
        assertEquals(listOf("codex"), fields.values("providers"))
        assertEquals(45, fields.getInt("limit"))
        assertFalse(fields.has("query"))
        assertFalse(fields.has("cwd"))
        val scoped = recentSessionFields("codex", workspace.cwd, "  android  ", 15)
        assertEquals("android", scoped.getString("query"))
        assertEquals("/data/source", scoped.getString("cwd"))
    }

    @Test fun providersAndRowsAreDistinctAndScopedToProvider() {
        val providers = importProviders(json("entries" to JSONArray()
            .put(json("provider" to "codex", "label" to "Codex"))
            .put(json("provider" to "disabled", "enabled" to false))
            .put(json("provider" to "test"))))
        assertEquals(mapOf("codex" to "Codex", "test" to "test"), providers)
        val one = entry("codex", "/a")
        val two = entry("test", "/a", "2026-09-26T09:05:00.000Z")
        val pages = mapOf(
            "codex" to json("entries" to JSONArray().put(one).put(one).put(entry("other", "/b"))),
            "test" to json("entries" to JSONArray().put(two)),
        )
        assertEquals(listOf(two, one), importSessionRows(pages))
    }

    @Test fun useListedCwdAndOnlyTargetMatchingWorkspace() {
        val row = entry("codex", "/data/alias")
        val fields = importSessionFields(row, workspace, scoped = true)
        assertEquals("work2", fields.str("workspaceId"))
        assertEquals("/data/alias", fields.str("cwd"))
        assertEquals("codex", fields.str("providerId"))
        assertEquals("session", fields.str("providerHandleId"))
        assertFalse(importSessionFields(row, workspace, false).has("workspaceId"))
        assertFalse(importSessionFields(row, null, false).has("workspaceId"))
        assertFalse(importSessionFields(entry("test", "/data/SOURCE"), workspace, false).has("workspaceId"))
        val windows = json("id" to "w", "cwd" to "C:\\work\\repo")
        assertEquals("w", importSessionFields(entry("test", "c:/WORK/repo/"), windows, false).str("workspaceId"))
        assertTrue(runCatching { importSessionFields(entry("test", ""), null, false) }.isFailure)
    }

    @Test fun unsupportedFeaturesAndDeniedPermissionsBlockImports() {
        val features = json("providersSnapshot" to true)
        val info = json("features" to features)
        assertNotNull(importSessionProblem(Json(), null))
        assertNull(importSessionProblem(info, null))
        assertNotNull(importSessionProblem(info, workspace))
        features.put("importSessionWorkspaceTarget", true)
        assertNull(importSessionProblem(info, workspace))
        val permissions = JSONArray().put("daemon.read").put("workspace.read")
        info.put("permissions", permissions)
        assertNotNull(importSessionProblem(info, workspace))
        permissions.put("workspace.write")
        assertNull(importSessionProblem(info, workspace))
    }

    @Test fun concurrentImportsReuseOnlyAnActiveMatchingProviderAndHandle() {
        val row = entry("codex", "/path")
        val agent = json("id" to "active", "provider" to "codex",
            "persistence" to json("sessionId" to "session"))
        val agents = listOf(agent)
        assertSame(agent, existingImportedSession(agents, row))
        assertNull(existingImportedSession(agents, entry("other", "/path")))
        agent.put("archivedAt", "2026-02-09")
        assertNull(existingImportedSession(agents, row))
    }

    @Test fun onlyResumedAgentsCanOpen() {
        val agent = json("id" to "a", "workspaceId" to "work2")
        assertSame(agent, importedSessionAgent(json("status" to "agent_resumed", "agent" to agent)))
        val duplicate = json("status" to "agent_create_failed", "error" to "already imported")
        assertEquals("already imported", runCatching { importedSessionAgent(duplicate) }.exceptionOrNull()?.message)
        assertTrue(runCatching { importedSessionAgent(json("agent" to agent)) }.isFailure)
        assertTrue(runCatching { importedSessionAgent(json("status" to "agent_resumed")) }.isFailure)
    }
}
