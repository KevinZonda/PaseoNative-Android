package com.kevinzonda.paseo

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.design.PaseoSheet
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.design.workspaceRefreshAction
import com.kevinzonda.paseo.feature.host.HostSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class WorkspaceRefreshTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun refreshKeepsSheetOpenAndBlocksRepeatedTapsUntilFinished() {
        val session = HostSession(Host(uuid(), "Demo", Endpoint("localhost"), "", ""))
        var requests = 0
        compose.setContent {
            if (mounted) PaseoSheet(
                { mounted = false }, title = ui("更多操作"),
                trailing = workspaceRefreshAction(session.refreshing) {
                    requests++
                    session.refreshing = true
                },
            ) { Text("Workspace content") }
        }
        val button = compose.onNodeWithContentDescription(ui("刷新工作区"))
        button.assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(ui("正在同步…")).assertIsDisplayed()
            .performTouchInput { click() }
        compose.onNodeWithText("Workspace content").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, requests)
            session.refreshing = false
        }
        button.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(2, requests) }
    }
}
