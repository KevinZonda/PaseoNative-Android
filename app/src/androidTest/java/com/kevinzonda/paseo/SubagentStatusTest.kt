package com.kevinzonda.paseo

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.chat.*
import com.kevinzonda.paseo.feature.subagent.Subagents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SubagentStatusTest {
    @get:Rule val compose = createComposeRule()
    private val state = Subagents().apply { bind("host", "parent") }
    private val connected = mutableStateOf(true)
    private val row = Entry(
        "tool",
        json(
            "type" to "tool_call", "callId" to "call", "status" to "completed",
            "detail" to json("type" to "sub_agent", "childSessionId" to "marker", "description" to "Review"),
        ),
        "turn", 1,
    )

    private fun show(motion: Boolean) {
        state.observeLaunches(listOf(row))
        compose.setContent {
            CompositionLocalProvider(LocalSubagents provides state, LocalMotion provides motion) {
                StreamToolGroup(listOf(row), connected.value, "", state::openLaunch) {}
            }
        }
    }

    private fun update(status: String) = compose.runOnIdle {
        val child = json("id" to "worker", "parentAgentId" to "parent", "toolCallId" to "call", "status" to status)
        state.accept(json("kind" to "upsert", "subagent" to child))
    }

    private fun icon(text: String) = compose.onNodeWithContentDescription(ui(text), useUnmergedTree = true)

    @Test fun launchWaitsForWorkerResultAndKeepsDetailTarget() {
        show(motion = true)
        compose.onNodeWithText(ui("已启动")).assertDoesNotExist()
        icon("已完成").assertDoesNotExist()
        update("running")
        icon("运行中").assertIsDisplayed()
        compose.onNodeWithText(ui("运行中")).assertDoesNotExist()
        update("completed")
        icon("运行中").assertDoesNotExist()
        icon("已完成").assertIsDisplayed()
        compose.onNodeWithText(ui("已完成")).assertDoesNotExist()
        compose.onNodeWithText("Review", substring = true).performClick()
        compose.runOnIdle { assertEquals("worker", state.selected) }
    }

    @Test fun childDrivesNameSweepAfterLaunchReturns() {
        compose.mainClock.autoAdvance = false
        update("running")
        show(motion = true)
        val name = compose.onNodeWithText("Review", substring = true, useUnmergedTree = true)
        fun nameChanges(): Boolean {
            val before = name.captureToImage().toPixelMap()
            compose.mainClock.advanceTimeBy(540)
            val after = name.captureToImage().toPixelMap()
            return (0 until before.height).any { y ->
                (0 until before.width).any { x -> before[x, y] != after[x, y] }
            }
        }
        assertTrue(nameChanges())
        update("completed")
        compose.mainClock.advanceTimeBy(300)
        assertFalse(nameChanges())
    }

    @Test fun reducedMotionKeepsIconsAndOfflineHidesStaleActivity() {
        show(motion = false)
        update("running")
        icon("运行中").assertIsDisplayed()
        compose.runOnIdle { connected.value = false }
        icon("运行中").assertDoesNotExist()
        compose.runOnIdle { connected.value = true }
        update("failed")
        icon("失败").assertIsDisplayed()
        update("canceled")
        icon("已取消").assertIsDisplayed()
        compose.onNodeWithText(ui("已取消")).assertDoesNotExist()
        update("unknown")
        icon("已取消").assertDoesNotExist()
        compose.onAllNodes(hasContentDescription("", substring = true), useUnmergedTree = true).assertCountEquals(0)
    }
}
