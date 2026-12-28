package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.feature.chat.ArchiveHead
import com.kevinzonda.paseo.feature.chat.ArchiveListener
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class WorkspaceProtocolTest {
    private fun info(vararg grants: String) = json(
        "permissions" to JSONArray(grants.toList()),
        "features" to json(
            "workspaceBaseBranch" to true,
            "entityMetadata" to true,
            "workspaceArchiveUndo" to true,
        ),
    )

    @Test fun featureAndPermissionGatesAreIndependent() {
        val tree = json("workspaceKind" to "worktree")
        val writer = info("workspace.write")
        val hub = info("hub.execute")
        assertTrue(writer.canSetBase(tree))
        assertFalse(writer.canSetBase(json("workspaceKind" to "checkout")))
        assertFalse(writer.canSetBase(tree.put("archivingAt", "now")))
        assertTrue(writer.canEditMetadata(true))
        assertFalse(writer.canEditMetadata(false))
        assertTrue(info("workspace.manage").canEditMetadata(false))
        assertFalse(hub.canEditMetadata(true))
        assertFalse(hub.canEditMetadata(false))
        assertTrue(hub.canUndoArchive())
        assertFalse(writer.canUndoArchive())
        assertFalse(Json().canUndoArchive())
        assertFalse(Json().canEditMetadata(true))
    }

    @Test fun patchPreservesJsonTypesAndExplicitDeletes() {
        val patch = metadataPatch("""{"color":null,"plugin":{"values":[true,2,"go"]}}""")
        assertTrue(patch.has("color") && patch.isNull("color"))
        val values = patch.obj("plugin").getJSONArray("values")
        assertTrue(values.getBoolean(0))
        assertEquals(2, values.getInt(1))
        assertEquals("go", values.getString(2))
        for (input in listOf("[]", "null", "{}", """{"":12}""", """{"x":1,"x":2}""", """{"a":1} 2""")) {
            assertTrue(input, runCatching { metadataPatch(input) }.isFailure)
        }
    }

    @Test fun mismatchedMissingAndArchivedDetailsCannotBeModified() {
        val row = json("id" to "a")
        val reply = json("agent" to row)
        assertSame(row, validateEntityDetail(reply, "a", true))
        assertTrue(runCatching { validateEntityDetail(reply, "b", true) }.isFailure)
        assertTrue(runCatching { validateEntityDetail(reply, "a", false) }.isFailure)
        row.put("archivedAt", "now")
        assertTrue(runCatching { validateEntityDetail(reply, "a", true) }.isFailure)
    }

    private fun entry(id: String, date: String, background: Boolean = false) =
        json("seq" to 1, "value" to json("id" to id, "workspaceId" to id,
            "archivedAt" to date, "background" to background))

    private fun snapshot(vararg items: Json) = json(
        "sync" to json("mode" to "snapshot", "epoch" to "e1", "headSeq" to 2),
        "snapshot" to json("items" to JSONArray(items.toList()),
            "meta" to json("hasOlder" to false, "complete" to true)),
    )

    @Test fun archiveHeadsSortHideBackgroundAndRejectSequenceGaps() {
        val head = ArchiveHead(null, snapshot(entry("b", "02"), entry("a", "02"), entry("hidden", "03", true)))
        assertEquals(listOf("a", "b"), head.rowsOrNull("")!!.map { it.str("workspaceId") })
        val event = json("upserts" to JSONArray().put(entry("c", "04")),
            "removals" to JSONArray().put(json("id" to "a", "seq" to 3)))
        val frame = json("epoch" to "e1", "seq" to 4, "prevSeq" to 2, "event" to event)
        assertTrue(head.applyUpdate(frame))
        assertEquals(listOf("c", "b"), head.rowsOrNull("")!!.map { it.str("workspaceId") })
        assertTrue(head.applyUpdate(frame))
        assertFalse(head.applyUpdate(frame.put("seq", 7)))
        assertFalse(head.applyUpdate(frame.put("prevSeq", 4).put("epoch", "e2")))
        event.put("meta", json("hasOlder" to true, "complete" to false))
        assertTrue(head.applyUpdate(frame.put("epoch", "e1")))
        assertNull(head.rowsOrNull(""))
    }

    @Test fun agentHeadUsesRequestedWorkspaceAndKeepsHostSearch() {
        val head = ArchiveHead("work", snapshot(entry("a", "02")))
        assertEquals("work", head.rowsOrNull("")!!.single().str("workspaceId"))
        assertNull(head.rowsOrNull("needle"))
    }

    @Test fun earlyUpdatesAreScopedByHostAssignedSubscriptionAndKind() {
        val sub = ArchiveListener("agent.archive.update")
        val first = json("subscriptionId" to "s")
        sub.accept("agent.archive.update", first)
        sub.accept("workspace.archive.update", json("subscriptionId" to "s"))
        sub.accept("agent.archive.update", json("subscriptionId" to "other"))
        sub.bind("s")
        assertSame(first, sub.updates.tryReceive().getOrNull())
        sub.accept("agent.archive.update", json("subscriptionId" to "other"))
        assertTrue(sub.updates.tryReceive().isFailure)
    }
}
