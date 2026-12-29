package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.navigation.sessionAncestors
import com.kevinzonda.paseo.navigation.sessionRoots
import com.kevinzonda.paseo.navigation.sessionTree
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionTreeProjectionTest {
    private fun directory(vararg edges: Pair<String, String>) = edges.associate { (id, parent) ->
        id to json("id" to id, "workspaceId" to "w", "labels" to json("paseo.parent-agent-id" to parent))
    }

    @Test fun sparseProjectionAndHighlightUseOnlyDirectoryLookups() {
        val agents = directory("root" to "", "child" to "root", "leaf" to "child", "other" to "root")
        val indexed = object : AbstractMap<String, Json>() {
            override val entries: Set<Map.Entry<String, Json>> get() = error("Unexpected directory traversal")
            override fun get(key: String) = agents[key]
        }
        assertEquals(listOf("child", "root"), sessionAncestors(indexed, "host", "leaf"))
        val root = WorkspaceTab(TabKind.Agent, "root")
        val leaf = WorkspaceTab(TabKind.Agent, "leaf")
        val terminal = WorkspaceTab(TabKind.Terminal, "child")
        val tabs = listOf(leaf, root, terminal, leaf.copy(title = "duplicate"), terminal)
        val rows = sessionTree(tabs, indexed, "host", emptySet())
        assertEquals(listOf(leaf, root, terminal), rows.map { it.tab })
        assertEquals(listOf(false, false, true), rows.map { it.lastSibling })
        assertEquals(listOf(0, 0, 0), rows.map { it.childCount })
    }

    @Test fun pathsStopAtTheFirstCycleMemberAndRespectProjectedTabs() {
        val agents = directory("leaf" to "child", "child" to "a", "a" to "b", "b" to "c",
            "c" to "a", "sibling" to "child", "other" to "b")
        assertEquals(setOf("a", "b", "c"), sessionRoots(agents, "host"))
        assertEquals(listOf("child", "a"), sessionAncestors(agents, "host", "leaf"))
        assertEquals(emptyList<String>(), sessionAncestors(agents, "host", "a"))
        assertEquals(listOf("b"), sessionAncestors(agents, "host", "other"))
        // Omitting c breaks the cycle, so a becomes a child of b in this projection.
        val tabs = listOf("a", "b", "child", "leaf", "sibling").map { WorkspaceTab(TabKind.Agent, it) }
        val rows = sessionTree(tabs, agents, "host", agents.keys)
        assertEquals(listOf("b", "a", "child", "leaf", "sibling"), rows.map { it.tab.id })
        assertEquals(listOf(0, 1, 2, 3, 3), rows.map { it.depth })
    }
}
