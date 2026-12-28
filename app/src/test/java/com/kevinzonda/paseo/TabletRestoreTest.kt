package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.chat.ToolInspector
import com.kevinzonda.paseo.navigation.TabletPage
import com.kevinzonda.paseo.navigation.TabletPaneKind
import com.kevinzonda.paseo.navigation.TabletPanels
import com.kevinzonda.paseo.navigation.TabletVisit
import org.junit.Assert.*
import org.junit.Test

class TabletRestoreTest {
    private val page = TabletPage({}) {}

    @Test fun lateTaskAndToolUpdatesKeepTheVisibleFileSelected() {
        val visit = TabletVisit("host" to "chat").apply {
            agents = true
            tool = "command"
            selected = TabletPaneKind.Files
        }
        val panels = TabletPanels(visit)
        panels.attach(TabletPaneKind.Agents, page)
        panels.attach(TabletPaneKind.Tools, page)
        assertEquals(TabletPaneKind.Files, panels.selected)
        assertEquals(TabletPaneKind.entries, panels.tabs)
        assertEquals("command", ToolInspector.forPane(panels).visibleCallId)
        panels.closeAll()
        assertNull(visit.tool)
        assertFalse(visit.agents)
    }

    @Test fun restoredToolRemainsSelectedWhenTheTaskListFinishesLater() {
        val visit = TabletVisit("host" to "chat").apply {
            agents = true
            tool = "command"
            selected = TabletPaneKind.Tools
        }
        val panels = TabletPanels(visit)
        panels.attach(TabletPaneKind.Tools, page)
        panels.attach(TabletPaneKind.Agents, page)
        assertEquals(TabletPaneKind.Tools, panels.selected)
        panels.show(TabletPaneKind.Agents)
        assertEquals(TabletPaneKind.Agents, visit.selected)
    }
}
