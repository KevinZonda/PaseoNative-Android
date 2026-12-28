package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.ProjectEdit
import com.kevinzonda.paseo.core.protocol.ProjectScriptSnapshot
import com.kevinzonda.paseo.core.protocol.SuggestedProjects
import com.kevinzonda.paseo.feature.workspace.ProjectAccess
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ProjectApiTest {
    @Test fun scriptsWriteBackOnlyAgainstTheirOriginalRevision() {
        val snapshot = ProjectScriptSnapshot(json(
            "repoRoot" to "/repo", "revision" to "v1", "ok" to true,
            "hasUncommittedWorktreeSetupChanges" to true,
            "config" to json("worktree" to json("setup" to "old"), "other" to 37),
        ))
        assertTrue(snapshot.hasUncommittedSetup)
        val updated = snapshot.updatedWith(snapshot.scripts.copy(setup = "new"))
        assertEquals("v1", updated.str("expectedRevision"))
        assertEquals("/repo", updated.str("repoRoot"))
        assertEquals("new", updated.obj("config").obj("worktree").str("setup"))
        assertEquals(37, updated.obj("config").getInt("other"))
        assertEquals("old", snapshot.scripts.setup)
    }

    @Test fun iconEditsCheckBothManagementAccessAndFeatureSupport() {
        val noIcon = ProjectAccess(Json())
        val supported = json("features" to json("projectCustomIcon" to true))
        val manager = ProjectAccess(supported)
        val readOnly = ProjectAccess(supported.put("permissions", JSONArray().put("workspace.read")))
        val rename = ProjectEdit.Rename("Studio")
        assertTrue(rename.allowed(noIcon))
        assertFalse(rename.allowed(readOnly))
        for (icon in listOf(ProjectEdit.Icon(null), ProjectEdit.Icon(byteArrayOf(1)))) {
            assertTrue(icon.allowed(manager))
            assertFalse(icon.allowed(noIcon))
            assertFalse(icon.allowed(readOnly))
        }
    }

    @Test fun suggestionsReapplyTheLatestProjectListAndKeepProviderErrors() {
        val suggestions = SuggestedProjects(json(
            "suggestions" to JSONArray().put(json("rootPath" to "/repo")),
            "providerErrors" to JSONArray().put(json("provider" to "p", "message" to "busy")),
        ))
        assertEquals("/repo", suggestions.excluding(emptyList()).single().str("rootPath"))
        assertTrue(suggestions.excluding(listOf(json("projectRootPath" to "/repo"))).isEmpty())
        assertEquals("busy", suggestions.errors.single().str("message"))
    }
}
