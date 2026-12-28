package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.ProjectAccess
import com.kevinzonda.paseo.core.protocol.projectIconFields
import com.kevinzonda.paseo.core.protocol.projectRenameFields
import com.kevinzonda.paseo.core.protocol.projectSuggestions
import com.kevinzonda.paseo.core.protocol.requireProjectAccepted
import com.kevinzonda.paseo.feature.workspace.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ProjectManagementTest {
    private val features = json(
        "projectList" to true, "projectSuggestions" to true, "projectAdd" to true,
        "projectRemove" to true, "projectCustomIcon" to true, "workspaceArchiveWarnings" to true,
    )

    @Test fun projectReadIsNotPermissionToModify() {
        fun access(vararg permissions: String) = ProjectAccess(
            json("features" to features, "permissions" to JSONArray(permissions.toList())),
        )
        val reader = access("workspace.read")
        assertTrue(reader.list && reader.suggestions)
        assertFalse(reader.add || reader.manage || reader.remove || reader.icon)
        assertFalse(access("hub.execute").suggestions)
        assertFalse(access().manage)
        val admin = access("workspace.read", "workspace.manage")
        assertTrue(admin.add && admin.manage && admin.remove && admin.icon && admin.inspect)
        val older = ProjectAccess(Json())
        assertFalse(older.remove || older.icon || older.suggestions || older.add)
    }

    @Test fun namesUseExplicitNullAndUploadsUseRawBase64() {
        assertEquals("New", projectRenameFields("p", " New ").getString("customName"))
        val clear = projectRenameFields("p", "   ")
        assertTrue(clear.has("customName") && clear.isNull("customName"))
        val upload = projectIconFields("p", byteArrayOf(1, 2, 3))
        assertEquals("p", upload.getString("projectId"))
        assertEquals("upload", upload.obj("source").getString("type"))
        assertEquals("AQID", upload.obj("source").getString("data"))
        val automatic = projectIconFields("p", null).obj("source")
        assertEquals("automatic", automatic.getString("type"))
        assertFalse(automatic.has("data"))
        assertTrue(runCatching { projectIconFields("p", ByteArray(512 * 1024 + 1)) }.isFailure)
        assertTrue(runCatching { projectIconFields("p", byteArrayOf()) }.isFailure)
    }

    @Test fun suggestionsExcludeBlankKnownAndDuplicatePaths() {
        val reply = json("suggestions" to JSONArray(
            listOf("", "/known", "/repo", "/repo").map { json("rootPath" to it) },
        ))
        val known = listOf(json("projectRootPath" to "/known"))
        assertEquals(listOf("/repo"), projectSuggestions(reply, known).map { it.str("rootPath") })
    }

    private fun blocked(workspace: String, warning: String) = json(
        "workspaceId" to workspace,
        "warnings" to JSONArray().put(json("message" to warning)),
    )

    @Test fun forceRequiresUnchangedRisksForEveryWorkspace() {
        val first = blocked("w1", "Uncommitted changes")
        val second = blocked("w2", "Running tasks")
        val reply = json("projectId" to "p", "accepted" to false, "error" to "Blocked",
            "blocked" to JSONArray().put(first).put(second))
        val risks = projectRemovalWarnings(reply, "p")
        assertEquals(listOf("Uncommitted changes"), risks.getValue("w1").warnings)
        val removal = ProjectRemoval(mapOf("w1" to "/1", "w2" to "/2"), risks)
        removal.recheck(json("results" to JSONArray().put(second).put(first)))
        assertTrue(runCatching {
            removal.recheck(json("results" to JSONArray().put(first).put(blocked("w2", "New risk"))))
        }.isFailure)
        assertTrue(runCatching { removal.recheck(json("results" to JSONArray().put(first))) }.isFailure)
        assertTrue(runCatching { projectRemovalWarnings(reply, "other") }.isFailure)
        val failed = json("workspaceId" to "w1", "warnings" to JSONArray().put(
            json("message" to "Could not check", "code" to "check_failed"),
        ))
        reply.put("blocked", JSONArray().put(failed))
        assertTrue(runCatching { projectRemovalWarnings(reply, "p") }.isFailure)
    }

    @Test fun unsuccessfulPartialRemovalCannotBeReportedAsSuccess() {
        val reply = json("projectId" to "p", "accepted" to false,
            "removedWorkspaceIds" to JSONArray().put("w"), "error" to "Directory left behind")
        assertEquals("Directory left behind", runCatching {
            projectRemovalWarnings(reply, "p")
        }.exceptionOrNull()?.message)
        val accepted = json("projectId" to "p", "accepted" to true)
        assertTrue(projectRemovalWarnings(accepted, "p").isEmpty())
        assertTrue(runCatching { accepted.requireProjectAccepted("another") }.isFailure)
    }

    @Test fun removalTracksOnlyTheApprovedProject() {
        val rows = listOf(
            json("projectId" to "p", "id" to "first", "workspaceDirectory" to "/main"),
            json("projectId" to "p", "id" to "second", "cwd" to "/branch"),
            json("projectId" to "q", "id" to "third", "cwd" to "/other"),
        )
        assertEquals(mapOf("first" to "/main", "second" to "/branch"), projectWorkspacePaths(rows, "p"))
    }
}
