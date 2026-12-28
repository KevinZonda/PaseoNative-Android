package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.confirmsEmptyWorkspace
import com.kevinzonda.paseo.feature.workspace.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class WorkspaceArchiveTest {
    private val empty = ArchiveContents(
        projectId = "p", kind = "local_checkout", local = true, sessions = emptySet(),
        running = emptyMap(), draftWarning = "", drafts = emptySet(), activeServices = false, idle = true,
    )
    private val clean = ArchiveReview(empty, true, WorkspaceArchiveRisk(emptyList(), false), 0, true)

    @Test fun onlyOrdinaryProjectDirectoriesAreEligible() {
        val w = json("projectId" to "p", "workspaceDirectory" to "C:\\src\\demo")
        assertFalse(w.isLocalArchiveTarget())
        for (kind in listOf("directory", "checkout", "local_checkout")) {
            assertTrue(w.put("workspaceKind", kind).isLocalArchiveTarget())
        }
        assertFalse(w.put("workspaceKind", "worktree").isLocalArchiveTarget())
        w.put("workspaceKind", "directory")
        assertFalse(w.put("worktreeSlug", "owned").isLocalArchiveTarget())
        w.remove("worktreeSlug")
        assertFalse(w.put("isPaseoOwnedDirectory", true).isLocalArchiveTarget())
        w.remove("isPaseoOwnedDirectory")
        w.remove("projectId")
        assertFalse(w.isLocalArchiveTarget())
        assertFalse(clean.copy(contents = empty.copy(local = false)).immediate)
        assertTrue(clean.copy(contents = empty.copy(local = false)).confirmLoss)
    }

    @Test fun aMissingPartialOrStaleDirectoryCannotProveAnEmptyWorkspace() {
        val page = json("hasMore" to false)
        val reply = json("entries" to JSONArray())
        assertFalse(reply.confirmsEmptyWorkspace())
        assertTrue(reply.put("pageInfo", page).confirmsEmptyWorkspace())
        page.put("hasMore", true)
        assertFalse(reply.confirmsEmptyWorkspace())
        page.put("hasMore", false).put("totalCount", 1)
        assertFalse(reply.confirmsEmptyWorkspace())
        page.remove("totalCount")
        reply.getJSONArray("entries").put(json("agent" to json("id" to "a")))
        assertFalse(reply.confirmsEmptyWorkspace())
    }

    @Test fun directArchiveRequiresPositiveChecksAndNoWorkAtRisk() {
        assertTrue(clean.immediate)
        assertTrue(clean.warnings().isEmpty())
        for (review in listOf(
            clean.copy(supported = false), clean.copy(verifiedEmpty = false),
            clean.copy(terminals = null), clean.copy(terminals = 1),
            clean.copy(risk = legacyArchiveRisk(json())),
            clean.copy(contents = empty.copy(activeServices = true)),
            clean.copy(contents = empty.copy(idle = false)),
            clean.copy(contents = empty.copy(sessions = setOf("idle"))),
            clean.copy(contents = empty.copy(running = mapOf("a" to "Task"))),
            clean.copy(contents = empty.copy(drafts = setOf("draft"))),
            clean.copy(contents = empty.copy(draftWarning = "attachment")),
        )) assertFalse(review.toString(), review.immediate)
        assertTrue(clean.copy(contents = empty.copy(sessions = setOf("idle"))).warnings().isEmpty())
    }

    @Test fun hostTaskWarningIsShownOnceAndFileLossRequiresAnotherConfirmation() {
        fun warning(code: String) = workspaceArchiveRisk(json("results" to JSONArray().put(
            json("workspaceId" to "w", "warnings" to JSONArray().put(
                json("code" to code, "params" to json("count" to 1, "files" to 1), "message" to "warning")
            ))
        )), "w")
        val running = clean.copy(
            contents = empty.copy(running = mapOf("a" to "Task")), risk = warning("agents.running"),
        )
        assertFalse(running.immediate)
        assertFalse(running.confirmLoss)
        assertEquals(2, running.warnings().size)
        assertTrue(running.warnings().last().contains("Task"))
        val risky = clean.copy(risk = warning("worktree.uncommitted_changes"))
        assertFalse(risky.immediate)
        assertTrue(risky.confirmLoss)
    }

    @Test fun failedPluginInspectionCannotBeOverridden() {
        val failure = json("code" to "check_failed", "message" to "offline", "plugin" to json("name" to "Plugin"))
        val row = json("workspaceId" to "w", "warnings" to JSONArray().put(failure))
        assertThrows(IllegalStateException::class.java) {
            workspaceArchiveRisk(json("results" to JSONArray().put(row)), "w")
        }
    }

    @Test fun compactPathsKeepTheDriveAndProjectName() {
        assertEquals("C:\\…\\PaseoTUI", archivePath("C:\\Users\\Kevin\\Desktop\\BetterPaseo\\PaseoTUI"))
        assertEquals("/…/project", archivePath("/home/user/long/path/to/another/project/"))
        assertEquals("/src/demo", archivePath("/src/demo"))
    }
}
