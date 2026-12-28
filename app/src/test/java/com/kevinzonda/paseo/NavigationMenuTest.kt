package com.kevinzonda.paseo

import com.kevinzonda.paseo.navigation.*
import org.junit.Assert.*
import org.junit.Test

class NavigationMenuTest {
    @Test fun workspaceActionsRouteOfflineUsersToConnectionAndNeverRetainTheDraft() {
        val draft = NavigationMenu.Draft("workspace-2", "draft-1")
        assertEquals(NavigationMenu.Connection, workspaceMenu(draft.workspaceId, online = false))
        assertEquals(NavigationMenu.Workspace("workspace-2"), workspaceMenu(draft.workspaceId, online = true))
    }

    @Test fun losingTheConnectionKeepsLocalActionsAndDismissesRemotePrompts() {
        val agent = NavigationMenu.Agent("a")
        assertFalse(agent.requiresConnection())
        assertFalse(NavigationMenu.Draft("w", "d").requiresConnection())
        assertFalse(NavigationMenu.Connection.requiresConnection())
        assertFalse(NavigationMenu.Filter.requiresConnection())
        assertTrue(agent.copy(action = AgentAction.Rename).requiresConnection())
        assertTrue(agent.copy(action = AgentAction.Archive).requiresConnection())
        assertTrue(NavigationMenu.ImportHost.requiresConnection())
        assertTrue(NavigationMenu.OpenHostProject.requiresConnection())
        WorkspaceAction.entries.forEach { action ->
            assertTrue(NavigationMenu.Workspace("w", action).requiresConnection())
        }
    }
}
