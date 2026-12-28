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

    @Test fun aNewerChildNeverReplacesTheOnlyParentOrOpensAnInferredTab() {
        val child = last.put("labels", json("paseo.parent-agent-id" to first.id))
        val section = space.copy(agents = listOf(child, first))
        val summary = workspaceSummary(section, WorkspaceGroup())
        assertSame(first, summary.soleParent)
        assertSame(first, summary.recent)
        assertTrue(summary.group.tabs.isEmpty())
        val selected = WorkspaceGroup().select(WorkspaceTab(TabKind.Agent, child.id))
        val opened = workspaceSummary(section, selected)
        assertSame(first, opened.soleParent)
        assertSame(child, opened.currentAgent)
        assertNull(workspaceSummary(section, selected.select(WorkspaceTab(TabKind.Draft, "new"))).soleParent)
    }

    @Test fun directChatRequiresExactlyOneConversationAndNoOtherTabs() {
        val lone = space.copy(agents = listOf(first))
        val empty = WorkspaceGroup()
        val chat = WorkspaceTab(TabKind.Agent, "a")
        val open = empty.select(chat)
        assertSame(first, workspaceSummary(lone, empty).singleChat)
        assertSame(first, workspaceSummary(lone, open).singleChat)
        assertNull(workspaceSummary(space, empty).singleChat)
        assertNull(workspaceSummary(space, open).singleChat)
        assertNull(workspaceSummary(space.copy(agents = emptyList()), empty).singleChat)
        for (kind in listOf(TabKind.Draft, TabKind.Terminal)) {
            val extra = WorkspaceTab(kind, "extra")
            assertNull(workspaceSummary(lone, empty.select(extra)).singleChat)
            assertNull(workspaceSummary(lone, open.select(extra).select(chat)).singleChat)
        }
    }

    @Test fun onlyUntitledEmptyDraftsGetNumbersInVisualOrder() {
        val a = WorkspaceTab(TabKind.Draft, "a", draft = json("provider" to "codex").toString())
        val b = WorkspaceTab(TabKind.Draft, "b", draft = json("prompt" to "  ").toString())
        val tabs = listOf(a, WorkspaceTab(TabKind.Agent, "a"), a.copy(id = "c", title = "新建会话"),
            WorkspaceTab(TabKind.Terminal, "a"), b)
        assertEquals(listOf(a.key, b.key), blankDraftKeys(tabs))
        val edited = a.copy(draft = json("prompt" to "Review tests").toString())
        assertEquals(listOf(b.key), blankDraftKeys(WorkspaceGroup(tabs).select(edited).tabs))
    }

    @Test fun onlyOpenTabsCountAndTypesDoNotCollide() {
        val chat = WorkspaceTab(TabKind.Agent, "a")
        val terminal = WorkspaceTab(TabKind.Terminal, "a")
        val draft = WorkspaceTab(TabKind.Draft, "a")
        val group = WorkspaceGroup().select(chat).select(terminal).select(draft).select(terminal)
        val row = workspaceSummary(space, group)
        assertEquals(terminal, row.group.current)
        assertEquals(listOf(chat, terminal, draft), row.group.tabs)
        assertNull(row.currentAgent)
        assertSame(first, row.attention)
        assertSame(first, row.otherAttention)
        assertNull(row.indicator(workspaceTitle = false, expanded = false))
        assertEquals(listOf(last), row.history)
    }

    @Test fun closedChatsAreReachableWithoutReopeningEveryTab() {
        val row = workspaceSummary(space, WorkspaceGroup())
        assertTrue(row.group.tabs.isEmpty())
        assertSame(last, row.currentAgent)
        assertSame(first, row.otherAttention)
        assertFalse(row.empty)
        assertEquals(listOf(first), row.history)
        val opened = workspaceSummary(space, WorkspaceGroup().select(WorkspaceTab(TabKind.Agent, "a")))
        assertSame(first, opened.currentAgent)
        assertNull(opened.otherAttention)
        assertEquals(listOf(last), opened.history)
    }

    @Test fun missingAgentsLeaveAnEmptyWorkspaceButDraftsRemainSelectable() {
        val single = space.copy(agents = listOf(first))
        val chat = WorkspaceTab(TabKind.Agent, "a")
        val group = WorkspaceGroup().select(chat).select(WorkspaceTab(TabKind.Agent, "gone"))
        val row = workspaceSummary(single, group)
        assertFalse(row.empty)
        assertEquals(chat, row.group.current)
        assertSame(first, row.currentAgent)
        val empty = space.copy(agents = emptyList())
        assertTrue(workspaceSummary(empty, group).empty)
        assertFalse(workspaceSummary(empty, group.select(WorkspaceTab(TabKind.Draft, "d"))).empty)
        assertEquals(2, group.tabs.size)
    }

    @Test fun siblingApprovalOnlyBecomesTheMainStatusOnACollapsedWorkspaceTitle() {
        val pending = json("id" to "a", "attentionReason" to "permission")
        val tabs = WorkspaceGroup().select(WorkspaceTab(TabKind.Agent, "a")).select(WorkspaceTab(TabKind.Agent, "b"))
        val row = workspaceSummary(space.copy(agents = listOf(pending, last)), tabs)
        assertSame(last, row.indicator(workspaceTitle = false, expanded = false))
        assertSame(pending, row.otherAttention)
        assertSame(pending, row.indicator(workspaceTitle = true, expanded = false))
        assertNull(row.indicator(workspaceTitle = true, expanded = true))
    }

    @Test fun workspaceIdentityDistinguishesSameNamedConversationsAcrossWorktrees() {
        val main = json("projectDisplayName" to "App", "title" to "App", "branch" to "main")
        val feature = json("projectDisplayName" to "App", "title" to "Android", "branch" to "main")
        assertEquals("main", workspaceIdentity(main))
        assertEquals("Android", workspaceIdentity(feature))
        assertEquals("App", workspaceIdentity(json("title" to "App")))
    }
}
