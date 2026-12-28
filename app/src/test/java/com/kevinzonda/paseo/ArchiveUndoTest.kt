package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.chat.ArchiveUndo
import com.kevinzonda.paseo.feature.chat.supportsQuickUndo
import com.kevinzonda.paseo.feature.chat.workspaceArchivedAt
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.navigation.NavigationFilter
import com.kevinzonda.paseo.navigation.navigationCounts
import com.kevinzonda.paseo.navigation.navigationProjects
import com.kevinzonda.paseo.navigation.projects
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ArchiveUndoTest {
    @Test fun cancellationBelongsToOneWorkspaceEvenWithAnError() {
        val canceled = json(
            "workspaceId" to "w", "archivedAt" to Json.NULL, "canceled" to true,
            "error" to "Workspace archive was undone",
        )
        assertNull(canceled.workspaceArchivedAt("w"))
        assertTrue(runCatching { canceled.workspaceArchivedAt("other") }.isFailure)
        assertTrue(runCatching { canceled.put("archivedAt", "now").workspaceArchivedAt("w") }.isFailure)
    }

    @Test fun successfulArchiveNeedsAReceiptAndNoError() {
        val reply = json("workspaceId" to "w")
        assertTrue(runCatching { reply.workspaceArchivedAt("w") }.isFailure)
        assertEquals("stamp", reply.put("archivedAt", "stamp").workspaceArchivedAt("w"))
        assertTrue(runCatching { reply.workspaceArchivedAt("other") }.isFailure)
        assertTrue(runCatching { reply.put("error", "blocked").workspaceArchivedAt("w") }.isFailure)
    }

    @Test fun quickUndoRequiresReadManageAndAComparableArchiveTimestamp() {
        val flags = json("workspaceArchiveUndo" to true)
        val caps = json("features" to flags)
        assertFalse(caps.supportsQuickUndo())
        flags.put("workspaceArchiveList", true)
        assertTrue(caps.supportsQuickUndo())
        caps.put("permissions", JSONArray().put("workspace.read"))
        assertFalse(caps.supportsQuickUndo())
        caps.getJSONArray("permissions").put("workspace.manage")
        assertTrue(caps.supportsQuickUndo())
        flags.put("workspaceArchiveUndo", false)
        assertFalse(caps.supportsQuickUndo())
    }

    @Test fun optimisticHideAlsoRemovesChildRowsAndRevertsWithoutMutatingTheDirectory() {
        val spaces = listOf(json("id" to "a"), json("id" to "b"))
        val agents = listOf(
            json("id" to "child", "workspaceId" to "a", "title" to "find me"),
            json("id" to "visible", "workspaceId" to "b"),
        )
        fun visible(hidden: Set<String>, query: String = "") =
            navigationProjects(spaces, agents, emptySet(), query, NavigationFilter.All, hidden)
                .flatMap { it.workspaces }
        assertTrue(visible(setOf("a"), "find me").isEmpty())
        val remaining = visible(setOf("a")).single()
        assertEquals("b", remaining.workspace.id)
        assertEquals("visible", remaining.agents.single().id)
        val restored = visible(emptySet())
        assertEquals(listOf("a", "b"), restored.map { it.workspace.id })
        assertEquals("child", restored.first().agents.single().id)
    }

    @Test fun pendingHideAndCountsAreBoundToOneSocket() {
        fun session(uid: String) = HostSession(Host(uid, uid, Endpoint("ws://localhost:1"), "", "")).apply {
            spaces = listOf(json("id" to "w"))
            agents = listOf(json("id" to "a", "workspaceId" to "w"))
        }
        val first = session("one")
        val second = session("two")
        val old = Daemon(first.host, { _, _ -> })
        val replacement = Daemon(first.host, { _, _ -> })
        fun count() = navigationCounts(listOf(first, second)).toMap()[NavigationFilter.All]
        try {
            first.daemon = old
            first.pendingArchives["w"] = ArchiveUndo(old, "w", "Workspace")
            assertEquals(1, count())
            assertTrue(first.projects("", NavigationFilter.All).isEmpty())
            assertEquals(1, second.projects("", NavigationFilter.All).size)
            first.daemon = replacement
            assertEquals(2, count())
            assertEquals(1, first.projects("", NavigationFilter.All).size)
        } finally {
            old.close()
            replacement.close()
        }
    }
}
