package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.workspace.TabBook
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceGroup
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.navigation.foregroundAgent
import com.kevinzonda.paseo.navigation.launchTab
import org.junit.Assert.*
import org.junit.Test

class WorkspaceTabTest {
    @Test fun onlyUntouchedDraftDefaultsAreSafeToReuseOrClear() {
        val blank = WorkspaceTab(TabKind.Draft, "empty")
        assertTrue(blank.hasOnlyDraftDefaults())
        val inherited = json("provider" to "codex", "preferredModel" to "fast", "message" to "id",
            "title" to "", "prompt" to "  ", "fork" to null)
        assertTrue(blank.copy(draft = inherited.toString()).hasOnlyDraftDefaults())
        assertFalse(blank.copy(title = "Keep").hasOnlyDraftDefaults())
        assertFalse(blank.copy(kind = TabKind.Agent).hasOnlyDraftDefaults())
        assertFalse(blank.copy(kind = TabKind.Terminal).hasOnlyDraftDefaults())
        for (key in listOf("prompt", "title", "draftAttachmentNames", "fork", "model", "mode",
                "thinking", "custom", "profileHost", "creationRecovery", "futureField")) {
            val data = blank.fields().put(key, if (key == "mode") "" else "keep")
            assertFalse(key, blank.copy(draft = data.toString()).hasOnlyDraftDefaults())
        }
    }

    private val agent = WorkspaceTab(TabKind.Agent, "same")
    private val terminal = WorkspaceTab(TabKind.Terminal, "same", "PowerShell")
    private val draft =
        WorkspaceTab(
            TabKind.Draft,
            "d",
            draft = json("prompt" to "设计页面", "mode" to "safe").toString(),
        )
    private val book =
        TabBook()
            .enter("one", agent)
            .enter("one", draft)
            .enter("one", terminal)
            .enter("two", draft.copy(id = "d2"))

    @Test
    fun switchKeepsOrderAndIsolation() {
        val switched = book.enter("one", agent)
        assertEquals(listOf(agent, draft, terminal), switched["one"].tabs)
        assertEquals(agent, switched["one"].current)
        assertEquals(book["two"], switched["two"])
        assertEquals(switched, TabBook.decode(switched.encode()))
        assertEquals("设计页面", switched["one"].tabs[1].fields().str("prompt"))
    }

    @Test
    fun identicalShellTitlesAreDistinguishable() {
        val shell = terminal.copy(title = "C:\\Windows\\system32\\cmd.exe")
        val other = shell.copy(id = "other")
        val two = WorkspaceGroup().select(shell).select(other)
        assertEquals("cmd.exe 1", two.terminalTitle(shell))
        assertEquals("cmd.exe 2", two.terminalTitle(other))
        assertEquals(shell.title, two.close(setOf(other.key)).terminalTitle(shell))
    }

    @Test
    fun replaceDraftInPlaceEvenWithEarlyAgentUpdate() {
        val new = agent.copy(id = "committed")
        val sent = book.enter("one", new).replace("one", draft, "one", new)
        assertEquals(listOf(agent, new, terminal), sent["one"].tabs)
        assertEquals(new, sent["one"].current)
        assertFalse(sent["one"].tabs.any { it.kind == TabKind.Draft })
    }

    @Test
    fun worktreeCreationMovesOnlyItsDraft() {
        val sent = book.replace("one", draft, "three", agent.copy(id = "new"))
        assertEquals(listOf(agent, terminal), sent["one"].tabs)
        assertEquals("new", sent["three"].current?.id)
        assertEquals(book["two"], sent["two"])
    }

    @Test
    fun closeActiveThenOtherThenLast() {
        val current = book.enter("one", draft)["one"]
        val right = current.close(setOf(draft.key))
        assertEquals(terminal, right.current)
        val other = right.close(setOf(agent.key))
        assertEquals(terminal, other.current)
        val cleared = book.put("one", other.close(setOf(terminal.key)))
        assertTrue("one" !in cleared.groups)
        assertEquals(book["two"], cleared["two"])
    }

    @Test
    fun migrationSplitsLegacyHostAndDropsUnknownRows() {
        val agents =
            listOf("a" to "w", "b" to "other", "c" to "w").map { (id, w) ->
                json("id" to id, "workspaceId" to w)
            }
        val result = TabBook.migrate(listOf("c", "b", "c", "removed", "a"), agents)
        assertEquals(listOf("c", "a"), result["w"].tabs.map { it.id })
        assertEquals("c", result["w"].current?.id)
        assertEquals("b", result["other"].current?.id)
    }

    @Test
    fun latestManagedChildOnlyRestoresAfterExplicitOpenAndStaysClosedOnRestore() {
        val parent = json("id" to "parent", "workspaceId" to "w")
        val child = json(
            "id" to "child", "workspaceId" to "w", "updatedAt" to "2026-01-02",
            "labels" to json("paseo.parent-agent-id" to parent.id),
        )
        val directory = listOf(child, parent)
        val migrated = TabBook.migrate(listOf(parent.id), directory)
        assertEquals(listOf(parent.id), migrated["w"].tabs.map { it.id })
        assertSame(parent, migrated.launchTab()?.foregroundAgent(directory))

        val childTab = WorkspaceTab(TabKind.Agent, child.id)
        val reopened = TabBook.decode(migrated.enter("w", childTab).encode())
        assertSame(child, reopened.launchTab()?.foregroundAgent(directory))
        val closed = reopened.put("w", reopened["w"].close(setOf(childTab.key)))
        val restored = TabBook.decode(closed.encode())
        assertEquals(listOf(parent.id), restored["w"].tabs.map { it.id })
        assertSame(parent, restored.launchTab()?.foregroundAgent(directory))
    }

    @Test
    fun restoreUnknownTypeAndStaleSelection() {
        val row =
            json(
                "workspace" to "x",
                "selected" to "future",
                "tabs" to
                    org.json.JSONArray(
                        listOf(
                            agent.encode(),
                            agent.encode(),
                            json("kind" to "future", "id" to "a"),
                        )
                    ),
            )
        assertEquals(WorkspaceGroup(listOf(agent), agent.key), WorkspaceGroup.decode(row))
    }
}
