package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.ExplorerEntry
import com.kevinzonda.paseo.feature.files.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ExplorerOfflineTest {
    private val owner = WorkspaceKey("a", "work", "/repo")

    @Test
    fun cachedExpandedRowsRemainReadableButCannotAuthorizeWrites() = runBlocking {
        val history = ExplorerHistory()
        val snapshot = history.snapshot(owner)
        snapshot.folders["."] = FolderResult(listOf(ExplorerEntry("src", true, 0, "")))
        snapshot.folders["src"] = FolderResult(listOf(ExplorerEntry("src/App.kt", false, 20, "")))
        val position = history.position(owner)
        position.reveal("src")
        position.treeScroll = PanelPosition(1, 3)
        val tree = WorkspaceTree(null, owner.cwd, history.snapshot(owner))
        tree.load(position.expanded, false)
        assertTrue(tree.ready)
        assertFalse(tree.canCreateAt("src"))
        assertEquals(listOf("src", "src/App.kt"), tree.visibleRows(position).map { it.key })
        assertEquals("src/App.kt", tree.cachedMatches("app").single().path)
        assertEquals(PanelPosition(1, 3), history.position(owner).treeScroll)
    }

    @Test
    fun snapshotIsIsolatedAndRevocable() {
        val history = ExplorerHistory()
        val original = history.snapshot(owner)
        assertNotSame(original, history.snapshot(owner.copy(host = "b")))
        assertNotSame(original, history.snapshot(owner.copy(workspace = "other")))
        assertSame(original, history.snapshot(owner))
        assertNotSame(original, history.snapshot(owner.copy(cwd = "/other")))
        history.clearSnapshots(owner.host)
        assertNotSame(original, history.snapshot(owner))
        val recent = history.snapshot(owner)
        repeat(4) { history.snapshot(owner.copy(workspace = it.toString())) }
        assertNotSame(recent, history.snapshot(owner))
    }

    @Test
    fun replacementFeedRetainsRowsWithoutReusingOldSubscription() {
        fun update(id: String, path: String) = json("subscriptionId" to id,
            "files" to JSONArray().put(json("path" to path)))
        val original = ExplorerChanges()
        original.start(update("old", "cached"))
        val next = ExplorerChanges(original)
        assertFalse(next.fresh)
        assertSame(original.files, next.files)
        next.accept(update("old", "stale"))
        next.accept(update("new", "latest"))
        next.start(update("new", "initial"))
        assertTrue(next.fresh)
        assertEquals("latest", next.files!!.single().str("path"))
        next.accept(update("new", "ignored").put("diffTooLarge", true))
        assertFalse(next.fresh)
        assertNull(next.files)
    }
}
