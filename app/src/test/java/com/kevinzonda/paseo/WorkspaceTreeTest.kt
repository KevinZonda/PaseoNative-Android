package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.workspace.*
import com.kevinzonda.paseo.navigation.*
import org.junit.Assert.*
import org.junit.Test

class WorkspaceTreeTest {
    private val first = json("id" to "a", "updatedAt" to "2026-01-01", "status" to "running")
    private val last = json("id" to "b", "updatedAt" to "2026-01-02")
    private val space = NavigationWorkspace(json("id" to "w"), listOf(first, last))

    @Test fun onlyOpenTabsCountAndTypesDoNotCollide() {
        val chat = WorkspaceTab(TabKind.Agent, "a")
        val terminal = WorkspaceTab(TabKind.Terminal, "a")
        val draft = WorkspaceTab(TabKind.Draft, "a")
        val group = WorkspaceGroup().select(chat).select(terminal).select(draft).select(terminal)
        val row = workspaceSummary(space, group)!!
        assertEquals(terminal, row.group.current)
        assertEquals(listOf(chat, terminal, draft), row.group.tabs)
        assertNull(row.currentAgent)
        assertSame(first, row.attention)
        assertNull(row.historyAttention)
        assertEquals(listOf(last), row.history)
    }

    @Test fun closedChatsAreReachableWithoutReopeningEveryTab() {
        val row = workspaceSummary(space, WorkspaceGroup())!!
        assertTrue(row.group.tabs.isEmpty())
        assertSame(last, row.currentAgent)
        assertSame(first, row.historyAttention)
        assertTrue(row.expandable)
        assertEquals(listOf(first), row.history)
        val opened = workspaceSummary(space, WorkspaceGroup().select(WorkspaceTab(TabKind.Agent, "a")))!!
        assertSame(first, opened.currentAgent)
        assertNull(opened.historyAttention)
        assertEquals(listOf(last), opened.history)
    }

    @Test fun singleTabNeedsNoChildrenAndMissingAgentsCannotBeSelected() {
        val single = space.copy(agents = listOf(first))
        val chat = WorkspaceTab(TabKind.Agent, "a")
        val group = WorkspaceGroup().select(chat).select(WorkspaceTab(TabKind.Agent, "gone"))
        val row = workspaceSummary(single, group)!!
        assertFalse(row.expandable)
        assertEquals(chat, row.group.current)
        assertSame(first, row.currentAgent)
        assertNull(workspaceSummary(space.copy(agents = emptyList()), group))
        assertEquals(2, group.tabs.size)
    }
}
