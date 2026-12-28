package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.ExplorerEntry
import com.kevinzonda.paseo.core.protocol.findWorkspaceFiles
import com.kevinzonda.paseo.core.protocol.normalizeEntries
import com.kevinzonda.paseo.core.protocol.workspacePath
import com.kevinzonda.paseo.feature.files.*
import com.kevinzonda.paseo.ui.PanelSide
import com.kevinzonda.paseo.ui.panelDestination
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class WorkspaceDrawerTest {
    @Test
    fun directionAndTravelMatchPhonePanels() {
        for (side in listOf(PanelSide.Files, PanelSide.Sessions)) {
            val sign = side.sign
            assertEquals(
                PanelSide.Chat,
                panelDestination(side, false, .29f * sign, .29f * sign, 0f),
            )
            assertEquals(side, panelDestination(side, false, .35f * sign, .35f * sign, 0f))
            assertEquals(side, panelDestination(side, true, .75f * sign, -.25f * sign, 0f))
            assertEquals(
                PanelSide.Chat,
                panelDestination(side, true, .65f * sign, -.35f * sign, 0f),
            )
        }
    }

    @Test
    fun velocityOverridesDistanceInBothDirections() {
        for (side in listOf(PanelSide.Files, PanelSide.Sessions)) {
            val sign = side.sign
            assertEquals(side, panelDestination(side, false, .1f * sign, .1f * sign, 580f * sign))
            assertEquals(
                PanelSide.Chat,
                panelDestination(side, false, .81f * sign, .81f * sign, -580f * sign),
            )
        }
    }

    @Test
    fun tabletPreviewRestoresOnlyWithinItsWorkspaceAndYieldsToChanges() {
        val history = ExplorerHistory()
        val owner = WorkspaceKey("daemon", "project", "/repo")
        history.position(owner).tabletPreview.value = "src/Motion.kt"
        history.clearSnapshots(owner.host)
        assertEquals("src/Motion.kt", history.position(owner).tabletPreview.value)
        assertNull(history.position(owner.copy(host = "other")).tabletPreview.value)
        assertNull(history.position(owner.copy(workspace = "other")).tabletPreview.value)
        assertNull(history.position(owner.copy(cwd = "/elsewhere")).tabletPreview.value)
        history.position(owner).tab = ExplorerTab.Changes
        history.position(owner).tab = ExplorerTab.Files
        assertNull(history.position(owner).tabletPreview.value)
        history.position(owner).tabletPreview.value = "README.md"
        history.forget(owner.host)
        assertNull(history.position(owner).tabletPreview.value)
    }

    @Test
    fun historyIsolatedAndBounded() {
        val history = ExplorerHistory()
        val key = WorkspaceKey("a", "123", "src")
        val pos = history.position(key)
        pos.reveal("src/android/ui")
        pos.tab = ExplorerTab.Changes
        pos.treeScroll = PanelPosition(9, 32)
        assertEquals(setOf("src", "src/android", "src/android/ui"), pos.expanded)
        pos.toggle("src/android")
        assertEquals("src", pos.selected)
        assertSame(pos, history.position(key))
        assertEquals(PanelPosition(9, 32), history.position(key).treeScroll)
        assertEquals(ExplorerTab.Files, history.position(key.copy(host = "b")).tab)
        assertTrue(history.position(key.copy(workspace = "456")).expanded.isEmpty())
        assertTrue(history.position(key.copy(cwd = "other")).expanded.isEmpty())
        history.forget("a")
        assertTrue(history.position(key).expanded.isEmpty())
        val recent = history.position(key)
        repeat(35) { history.position(key.copy(workspace = "fresh$it")) }
        assertNotSame(recent, history.position(key))
    }

    @Test
    fun absoluteAndRelativeMatchesAreBoundedToRoot() {
        assertEquals("src/App.kt", workspacePath("C:\\repo\\src\\App.kt", "c:\\repo"))
        assertEquals("src/App.kt", workspacePath("./src/App.kt", "/repo"))
        assertEquals("file.md", workspacePath("/repo/file.md", "/repo/"))
        assertNull(workspacePath("C:\\repo-other\\foo", "C:\\repo"))
        assertNull(workspacePath("/Repo/foo", "/repo"))
        assertNull(workspacePath("D:\\file", "C:\\repo"))
        assertNull(workspacePath("src/../secrets", "/repo"))
        assertNull(workspacePath("..\\secrets", "/repo"))
        assertNull(workspacePath("//server/secrets", "/repo"))
        assertNull(workspacePath("app//src", "/repo"))
    }

    @Test
    fun wrongParentInvalidAndDuplicateEntriesAreIgnored() {
        val entries =
            listOf(
                json("path" to "src/app", "kind" to "directory"),
                json("path" to "src/app", "kind" to "file"),
                json("path" to "wrong", "kind" to "file"),
                json("path" to "../bad", "kind" to "file"),
                json("path" to "src/other", "kind" to "other"),
            )
        assertEquals(listOf("src/app"), normalizeEntries(entries, "/root", "src").map { it.path })
    }

    @Test
    fun hiddenAncestorsAreFilteredAndFoldersStayFirst() {
        val entries =
            listOf(
                ExplorerEntry(".hidden/a", false, 4, "2025"),
                ExplorerEntry("b", false, 5, "2024"),
                ExplorerEntry("A", false, 1, "2026"),
                ExplorerEntry("z", true, 0, "2023"),
            )
        fun sorted(order: ExplorerSort, descending: Boolean = false, hidden: Boolean = false) =
            sortedEntries(entries, order, descending, hidden).map { it.name }
        assertEquals(listOf("z", "A", "b"), sorted(ExplorerSort.Name))
        assertEquals(listOf("z", "b", "a", "A"), sorted(ExplorerSort.Size, true, true))
        assertEquals(listOf("z", "b", "A"), sorted(ExplorerSort.Modified))
    }

    @Test
    fun uncommittedFeedDeduplicatesPathsAndKeepsRenamesAndBinaries() {
        val feed = ExplorerChanges()
        val files = JSONArray()
            .put(json("path" to "a.kt"))
            .put(json("path" to "b.kt", "oldPath" to "before.kt"))
            .put(json("path" to "image.png", "status" to "binary"))
            .put(json("path" to "a.kt"))
        feed.start(json("subscriptionId" to "a", "files" to files))
        val rows = checkNotNull(feed.files)
        assertEquals(listOf("a.kt", "b.kt", "image.png"), rows.map { it.str("path") })
        assertEquals("before.kt", rows[1].str("oldPath"))
        assertEquals("binary", rows[2].str("status"))
    }

    @Test
    fun earlyUpdatesAndSubscriptionsDoNotLeak() {
        val feed = ExplorerChanges()
        fun snapshot(id: String, file: String) =
            json(
                "subscriptionId" to id,
                "files" to JSONArray().put(json("path" to file)),
            )
        feed.accept(snapshot("a", "new"))
        feed.accept(snapshot("b", "invalid"))
        feed.start(snapshot("a", "old"))
        assertEquals("new", feed.files!!.single().str("path"))
        feed.accept(snapshot("b", "invalid"))
        assertEquals("new", feed.files!!.single().str("path"))
        feed.accept(snapshot("a", "abc").put("diffTooLarge", true))
        assertNull(feed.files)
        assertNotNull(feed.error)
        feed.accept(snapshot("a", "restored"))
        assertNull(feed.error)
        assertEquals("restored", feed.files!!.single().str("path"))
    }

    @Test
    fun liveDirectoryAndDiff() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1")
        runBlocking {
            val feed = ExplorerChanges()
            val host =
                Host.create(
                    "drawers",
                    parseEndpoint("127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864")),
                )
            val daemon =
                Daemon(
                    host,
                    { type, p -> if (type == "checkout_diff_update") launch { feed.accept(p) } },
                )
            try {
                daemon.connect()
                daemon.subscribeSession()
                val workspace =
                    daemon
                        .rpc("fetch_workspaces_request", json("subscribe" to Json()))
                        .rows("entries")
                        .first {
                            it.cwd.contains("paseo-native-test-") && it.cwd.endsWith("PaseoNative")
                        }
                val tree = WorkspaceTree(daemon, workspace.cwd)
                tree.load(emptySet(), false)
                assertTrue(tree.visibleRows(ExplorerPosition()).any { it.key == "README.md" })
                val matches = daemon.findWorkspaceFiles(workspace.cwd, "README")
                assertTrue(matches.any { it.path == "README.md" })
                val watch = launch { feed.watch(daemon, workspace.cwd) }
                try {
                    withTimeout(10_000) {
                        while (feed.files == null && feed.error == null) delay(50)
                    }
                    assertNull(feed.error)
                    val readme = checkNotNull(feed.files).single { it.str("path") == "README.md" }
                    assertTrue(readme.getLong("additions") >= 2L)
                } finally {
                    watch.cancelAndJoin()
                }
            } finally {
                daemon.close()
            }
        }
    }
}
