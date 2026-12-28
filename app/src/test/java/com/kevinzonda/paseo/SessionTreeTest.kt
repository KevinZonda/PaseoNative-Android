package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.navigation.*
import org.junit.Assert.*
import org.junit.Test

class SessionTreeTest {
    private fun agent(id: String, parent: String = "", host: String = "host", workspace: String = "w") =
        json("id" to id, "workspaceId" to workspace, "labels" to json(
            "paseo.parent-agent-id" to parent,
            "paseo.parent-server-id" to host,
        ))

    private fun chat(id: String) = WorkspaceTab(TabKind.Agent, id)
    private fun List<Json>.directory() = associateBy { it.id }

    @Test fun foldedByDefaultWithStableSiblingOrderAndTypedKeys() {
        val agents = listOf(agent("root"), agent("a", "root"), agent("b", "root"),
            agent("inner", "b"), agent("other")).directory()
        val draft = WorkspaceTab(TabKind.Draft, "b")
        val terminal = WorkspaceTab(TabKind.Terminal, "root")
        val tabs = listOf(chat("inner"), draft, chat("b"), chat("root"), terminal, chat("a"), chat("other"))
        fun tree(vararg ids: String) = sessionTree(tabs, agents, "host", ids.toSet())
        val folded = tree()
        assertEquals(listOf(draft, chat("root"), terminal, chat("other")), folded.map { it.tab })
        assertEquals(listOf(0, 2, 0, 0), folded.map { it.childCount })
        assertEquals(folded, tree("b"))
        assertEquals(listOf(draft, chat("root"), chat("b"), chat("a"), terminal, chat("other")),
            tree("root").map { it.tab })
        val expanded = tree("root", "b")
        assertEquals(listOf(draft, chat("root"), chat("b"), chat("inner"), chat("a"), terminal, chat("other")),
            expanded.map { it.tab })
        assertEquals(listOf(0, 0, 1, 2, 1, 0, 0), expanded.map { it.depth })
        assertEquals(listOf(false, false, false, true, true, false, true), expanded.map { it.lastSibling })
        assertEquals(setOf("root", "other"), sessionRoots(agents, "host"))
        assertEquals(listOf("b", "root"), sessionAncestors(agents, "host", "inner"))
    }

    @Test fun onlyHiddenDescendantsContributeAttention() {
        val root = agent("root").put("attentionReason", "permission")
        val running = agent("running", "root").put("status", "running")
        val failed = agent("failed", "root").put("status", "error")
        val pending = agent("pending", "running").put("attentionReason", "permission")
        val agents = listOf(root, running, failed, pending).directory()
        val tabs = agents.keys.map(::chat)
        fun tree(vararg ids: String) = sessionTree(tabs, agents, "host", ids.toSet())
        assertSame(pending, tree().single().attention)
        val partial = tree("root")
        assertNull(partial[0].attention)
        assertSame(pending, partial[1].attention)
        assertTrue(tree("root", "running").all { it.attention == null })
        pending.remove("attentionReason")
        assertSame(failed, tree().single().attention)
        failed.put("status", "closed")
        assertSame(running, tree().single().attention)
        running.put("status", "idle")
        assertNull(tree().single().attention)
    }

    @Test fun onlyLinkParentsInThisHostWorkspaceAndInput() {
        val agents = listOf(agent("root"), agent("legacy", "root", host = ""), agent("orphan", "absent"),
            agent("remote", "root", host = "different"), agent("other", "root", workspace = "another"),
            agent("self", "self")).directory()
        val roots = setOf("root", "orphan", "remote", "other", "self")
        assertEquals(roots, sessionRoots(agents, "host"))
        assertEquals(roots.toList(), sessionTree(agents.keys.map(::chat), agents, "host", emptySet()).map { it.tab.id })
        assertEquals(listOf("root"), sessionAncestors(agents, "host", "legacy"))
        assertTrue(sessionAncestors(agents, "host", "absent").isEmpty())
        val hiddenParent = listOf(chat("legacy"), WorkspaceTab(TabKind.Terminal, "root"))
        assertEquals(hiddenParent, sessionTree(hiddenParent, agents, "host", emptySet()).map { it.tab })
    }

    @Test fun cyclesRemainReachableWithoutDuplicatingTheirDescendants() {
        val agents = listOf(agent("child", "a"), agent("b", "c"), agent("a", "b"), agent("c", "a")).directory()
        val tabs = agents.keys.map(::chat) + chat("a")
        assertEquals(setOf("b", "a", "c"), sessionRoots(agents, "host"))
        assertEquals(listOf("a"), sessionAncestors(agents, "host", "child"))
        assertEquals(listOf("b", "a", "child", "c"),
            sessionTree(tabs, agents, "host", agents.keys).map { it.tab.id })
    }

    @Test fun longChainsProjectWithoutUsingTheCallStack() {
        val agents = (1..3000).map { agent(it.toString(), (it - 1).toString()) }.reversed().directory()
        val tabs = agents.keys.map(::chat)
        assertEquals("1", sessionTree(tabs, agents, "host", emptySet()).single().tab.id)
        assertEquals(tabs.lastIndex, sessionTree(tabs, agents, "host", agents.keys).last().depth)
        assertEquals(tabs.lastIndex, sessionAncestors(agents, "host", "3000").size)
    }
}
