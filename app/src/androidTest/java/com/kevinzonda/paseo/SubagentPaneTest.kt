package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.feature.subagent.SubagentPresentation
import com.kevinzonda.paseo.navigation.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SubagentPaneTest {
    @get:Rule val compose = createComposeRule()

    private var mounted by mutableStateOf(true)

    @After fun dispose() {
        // Dispose COUI springs on the main looper before the test scheduler closes.
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun detailStaysLiveWhileParentRemainsInteractive() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val state = model.subagents
        val panels = TabletPanels()
        val parent = json("id" to "parent", "title" to "Parent", "provider" to "claude")
        var clicks = 0
        fun update(title: String, status: String) {
            state.accept(json("kind" to "upsert", "subagent" to json(
                "id" to "child", "parentAgentId" to parent.id, "title" to title,
                "description" to "Check sync results",
                "status" to status, "provider" to "codex",
            )))
        }
        compose.runOnIdle {
            state.bind("test", parent.id)
            update("Sync", "running")
            state.showList()
        }
        compose.setContent {
            if (!mounted) return@setContent
            CompositionLocalProvider(LocalWorkspaceLayout provides WorkspaceLayout(300, 336)) {
                Row(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalTabletPanels provides panels) {
                        Text("Chat", Modifier.clickable { clicks++ }.padding(12.dp))
                        if (state.visible) SubagentPresentation(model, parent, state.all, emptyList<Json>())
                    }
                    Box(Modifier.weight(1f).widthIn(max = 336.dp)) { panels.Content() }
                }
            }
        }
        compose.onNodeWithText("Sync").performClick()
        compose.onNodeWithContentDescription(ui("返回子代理列表")).assertIsDisplayed()
        compose.onNodeWithText("Chat").performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, clicks)
            assertEquals(TabletPaneKind.Agents, panels.selected)
            assertEquals("child", state.selected)
            update("Done", "completed")
        }
        compose.onNodeWithText("Done").assertIsDisplayed()
        val provider = compose.onNodeWithContentDescription("Codex").getUnclippedBoundsInRoot()
        val description = compose.onNodeWithText("Check sync results").getUnclippedBoundsInRoot()
        assertEquals(provider.left, description.left)
        compose.runOnIdle { panels.show(TabletPaneKind.Files) }
        compose.onNodeWithText("Done").assertDoesNotExist()
        compose.runOnIdle { panels.show(TabletPaneKind.Agents) }
        compose.onNodeWithContentDescription(ui("返回子代理列表")).performClick()
        compose.runOnIdle {
            assertTrue(state.visible)
            assertTrue(state.selected.isEmpty())
        }
        compose.onNodeWithText("Done").assertIsDisplayed()
    }
}
