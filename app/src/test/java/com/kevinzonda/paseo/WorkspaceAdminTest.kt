package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.archivedFromHistory
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.core.protocol.workspaceAttentionRequest
import com.kevinzonda.paseo.core.protocol.workspaceRecoveryDescription
import com.kevinzonda.paseo.feature.workspace.legacyArchiveRisk
import com.kevinzonda.paseo.feature.workspace.workspaceArchiveRisk
import com.kevinzonda.paseo.feature.workspace.workspaceLabelName
import com.kevinzonda.paseo.feature.workspace.workspaceRunningTasks
import com.kevinzonda.paseo.navigation.NavigationFilter
import com.kevinzonda.paseo.navigation.navigationProjects
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class WorkspaceAdminTest {
    private fun info(vararg permissions: String) =
        json(
            "permissions" to JSONArray(permissions.toList()),
            "features" to json("workspaceMarkUnread" to true),
        )

    @Test fun permissionsAndReadStateFollowHost() {
        val write = info("workspace.write")
        assertTrue(Json().workspaceAllows("workspace.manage"))
        assertFalse(info().workspaceAllows("workspace.manage"))
        assertFalse(info("hub.execute").workspaceAllows("workspace.manage"))
        assertTrue(info("hub.execute").workspaceAllows("workspace.manage", hub = true))
        assertNull(workspaceAttentionRequest(info("workspace.read"), "attention"))
        assertNull(workspaceAttentionRequest(Json(), "done"))
        assertEquals("workspace.mark_unread.request", workspaceAttentionRequest(write, "done"))
        listOf("running", "needs_input", "waiting").forEach {
            assertNull(workspaceAttentionRequest(write, it))
        }
        listOf("attention", "failed").forEach {
            assertEquals("workspace.clear_attention.request", workspaceAttentionRequest(write, it))
        }
    }

    @Test fun normalizeLabelsAndSearchWorkspaceByTag() {
        val name = workspaceLabelName("   新\t  模块  ")
        assertEquals("新 模块", name)
        val w = json("id" to "a", "labels" to JSONArray().put(name))
        val projects = navigationProjects(listOf(w), emptyList(), emptySet(), "模块", NavigationFilter.All)
        assertEquals("a", projects.single().first.id)
    }

    private fun inspect(vararg warnings: Json) =
        json("results" to JSONArray().put(json("workspaceId" to "w", "warnings" to JSONArray(warnings.toList()))))

    @Test fun archiveCannotForceAnUnknownOrFailedCheck() {
        assertFalse(workspaceArchiveRisk(inspect(), "w").force)
        assertThrows(IllegalStateException::class.java) { workspaceArchiveRisk(inspect(), "other") }
        assertThrows(IllegalStateException::class.java) {
            workspaceArchiveRisk(inspect(json("code" to "check_failed", "message" to "disk error")), "w")
        }
        assertThrows(IllegalStateException::class.java) {
            workspaceArchiveRisk(inspect().put("error", "offline"), "w")
        }
        val dirty = json("code" to "worktree.uncommitted_changes", "params" to json("files" to 7), "message" to "dirty")
        val folder = json("code" to "directory.not_empty", "params" to json("entries" to 2), "message" to "files")
        val plugin = json("message" to "in use", "plugin" to json("name" to "Plugin"))
        val risk = workspaceArchiveRisk(inspect(dirty, folder, plugin), "w")
        assertTrue(risk.force)
        assertTrue(risk.warnings.first().contains("7"))
        assertTrue(risk.warnings[1].contains("永久删除"))
        assertTrue(risk.warnings.last().contains("Plugin"))
        assertFalse(legacyArchiveRisk(json("aheadOfOrigin" to 5)).force)
        assertTrue(legacyArchiveRisk(json("isDirty" to true)).force)
    }

    @Test fun archiveCountsOnlyRunningTasksInTargetWorkspace() {
        val active = json("workspaceId" to "a", "status" to "running")
        val midTurn = json("workspaceId" to "a", "turn" to json("phase" to "waiting"))
        val other = json("workspaceId" to "b", "status" to "running")
        val ended = json("workspaceId" to "a", "status" to "running", "archivedAt" to "yesterday")
        assertEquals(listOf(active, midTurn), workspaceRunningTasks("a", listOf(active, midTurn, other, ended)))
    }

    @Test fun historyInferenceSkipsActiveWorkspacesAndRecoveryRejectsStaleTargets() {
        fun row(id: String, archive: String) = json("agent" to json("workspaceId" to id, "archivedAt" to archive))
        val rows = listOf(row("a", "1"), row("b", "2"), row("b", "3"), row("c", ""))
        val archived = archivedFromHistory(rows, setOf("a")).single()
        assertEquals("b", archived.str("workspaceId"))
        assertEquals("3", archived.str("archivedAt"))
        assertEquals(2, archived.rows("agents").size)
        val state = json("workspaceId" to "b", "kind" to "recoverable", "action" to "recreate_directory")
        assertTrue(workspaceRecoveryDescription(state, "b").contains("空目录"))
        assertThrows(IllegalStateException::class.java) { workspaceRecoveryDescription(state, "a") }
        assertThrows(IllegalStateException::class.java) {
            workspaceRecoveryDescription(state.put("kind", "unavailable"), "b")
        }
    }
}
