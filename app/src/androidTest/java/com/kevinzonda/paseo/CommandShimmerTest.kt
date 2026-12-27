package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CommandShimmerTest {
    @get:Rule val compose = createComposeRule()

    private val command = "echo " + "M".repeat(24)
    private fun tool(id: Long, status: String, type: String = "shell") = Entry(
        "tool:$id",
        json("type" to "tool_call", "status" to status,
            "detail" to json("type" to type, "command" to command)),
        "turn", id,
    )

    private val entries = mutableStateOf(listOf(tool(1, "running")))
    private val connected = mutableStateOf(true)
    private val motion = mutableStateOf(true)

    private fun showTools() {
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides motion.value) {
                Box(Modifier.width(260.dp).background(Color.White)) {
                    StreamToolGroup(entries.value, connected.value, "", null) {}
                }
            }
        }
    }

    @Test fun sweepMovesRightAndOnlyRecolorsText() {
        compose.mainClock.autoAdvance = false
        showTools()
        val row = compose.onNodeWithText(command)
        val base = row.captureToImage().toPixelMap()
        fun highlightCenter(): Float {
            val frame = row.captureToImage().toPixelMap()
            var count = 0
            var total = 0f
            for (y in 0 until base.height) for (x in 0 until base.width) {
                if (base[x, y] == frame[x, y]) continue
                assertTrue("Sweep leaked onto the background", base[x, y] != Color.White)
                count++
                total += x
            }
            assertTrue("No text was highlighted", count > 0)
            return total / count
        }
        compose.mainClock.advanceTimeBy(400)
        val first = highlightCenter()
        compose.mainClock.advanceTimeBy(400)
        assertTrue(highlightCenter() > first)
    }

    @Test fun runningStateIsAccessibleAndStopsOnDisconnectOrCompletion() {
        showTools()
        val running = ui("运行中")
        compose.onNodeWithText(running).assertDoesNotExist()
        compose.onNodeWithContentDescription(running).assertDoesNotExist()
        compose.onNodeWithText(command).assert(hasStateDescription(running + ui("，") + ui("已收起")))
        compose.runOnIdle { motion.value = false }
        compose.onNodeWithText(running).assertIsDisplayed()
        compose.runOnIdle {
            motion.value = true
            connected.value = false
        }
        compose.onNodeWithText(running).assertIsDisplayed()
        compose.onNodeWithText(command).assert(hasStateDescription(ui("已收起")))
        compose.runOnIdle { connected.value = true }
        compose.onNodeWithText(command).assert(hasStateDescription(running + ui("，") + ui("已收起")))
        compose.runOnIdle {
            entries.value = listOf(tool(1, "completed"))
        }
        compose.onNodeWithContentDescription(ui("完成")).assertDoesNotExist()
        compose.runOnIdle { entries.value = listOf(tool(1, "failed")) }
        compose.onNodeWithContentDescription(ui("失败")).assertDoesNotExist()
        compose.onNodeWithText(ui("失败")).assertDoesNotExist()
        val header = compose.onNode(hasText(ui("执行命令")) and hasClickAction())
        header.performClick()
        compose.onNodeWithContentDescription(ui("失败")).assertIsDisplayed()
        compose.onNodeWithText(ui("失败")).assertDoesNotExist()
        header.performClick()
        compose.runOnIdle { entries.value = listOf(tool(1, "canceled")) }
        compose.onNodeWithContentDescription(ui("已取消")).assertDoesNotExist()
        compose.onNodeWithText(ui("已取消")).assertDoesNotExist()
        header.performClick()
        compose.onNodeWithContentDescription(ui("已取消")).assertIsDisplayed()
        header.performClick()
        compose.onNodeWithContentDescription(ui("已取消")).assertDoesNotExist()
    }

    @Test fun mixedGroupShimmersWhileAnyCommandRuns() {
        val read = tool(2, "running", "read")
        entries.value = listOf(tool(1, "executing"), read)
        showTools()
        val summary = compose.onNodeWithText(toolSummary(entries.value))
        summary.assert(hasStateDescription(ui("运行中") + ui("，") + ui("已收起")))
        compose.onNodeWithContentDescription(ui("运行中")).assertDoesNotExist()
        compose.runOnIdle { entries.value = listOf(tool(1, "completed"), read) }
        summary.assert(hasStateDescription(ui("已收起")))
        compose.onNodeWithContentDescription(ui("运行中")).assertIsDisplayed()
    }
}
