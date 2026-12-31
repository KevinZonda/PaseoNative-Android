package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.feature.chat.Chat
import com.kevinzonda.paseo.navigation.*
import com.kevinzonda.paseo.ui.PanelSide
import com.kevinzonda.paseo.ui.SidePanel
import com.kevinzonda.paseo.ui.SidePanelState
import com.kevinzonda.paseo.ui.rememberSidePanel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TabletPanelsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun openInspectorSurvivesRotationToNarrowDrawerAndCanStayClosed() {
        val workspace = TabletWorkspace(InstrumentationRegistry.getInstrumentation().targetContext)
        val owner = "host" to "chat"
        workspace.filesOwner = owner
        var wide by mutableStateOf(false)
        lateinit var drawer: SidePanelState
        compose.setContent {
            key(wide) {
                CompositionLocalProvider(
                    LocalWorkspaceLayout provides if (wide) WorkspaceLayout(268, 320) else WorkspaceLayout(),
                    LocalMotion provides false,
                ) {
                    drawer = rememberSidePanel(workspace, owner)
                    SidePanel({}, drawer, { Text("preview") }, workspace = workspace, owner = owner) {
                        Text("chat")
                    }
                }
            }
        }
        compose.onNodeWithText("preview").assertIsDisplayed()
        compose.runOnIdle { kotlinx.coroutines.runBlocking { drawer.close() } }
        compose.runOnIdle {
            assertNull(workspace.filesOwner)
            wide = true
        }
        compose.runOnIdle { assertEquals(PanelSide.Chat, drawer.target) }
    }

    @Test fun closingThePaneDismissesItsOwnersButSwitchingToFilesKeepsThem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val workspace = TabletWorkspace(context)
        val drawer = SidePanelState(PanelSide.Chat).apply { motion = false }
        var tools by mutableStateOf(false)
        var agents by mutableStateOf(false)
        var mounted by mutableStateOf(true)
        lateinit var panels: TabletPanels
        compose.setContent {
            if (!mounted) return@setContent
            CouiTheme {
                CompositionLocalProvider(
                    LocalWorkspaceLayout provides WorkspaceLayout(268, 320),
                    LocalMotion provides false,
                ) {
                    SidePanel(
                        drawerState = drawer, workspace = workspace, owner = "test" to "chat",
                        drawerContent = { Text("Sessions") }, filesContent = { Text("Files content") },
                    ) {
                        panels = checkNotNull(LocalTabletPanels.current)
                        Text("Chat")
                        if (tools) TabletPane(TabletPaneKind.Tools, { tools = false }) { Text("Tool output") }
                        if (agents) TabletPane(TabletPaneKind.Agents, { agents = false }) { Text("Live task") }
                    }
                }
            }
        }
        compose.runOnIdle { tools = true }
        compose.onNodeWithText("Tool output").assertIsDisplayed()
        compose.runOnIdle { agents = true }
        compose.onNodeWithText("Live task").assertIsDisplayed()
        compose.runOnIdle { panels.show(TabletPaneKind.Files) }
        compose.onNodeWithText("Files content").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(tools && agents)
            assertEquals("test" to "chat", workspace.filesOwner)
            panels.show(TabletPaneKind.Tools)
        }
        compose.onNodeWithText("Tool output").assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("关闭侧栏")).performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(tools || agents || drawer.isOpen)
            assertNull(workspace.filesOwner)
            mounted = false
        }
    }
}
