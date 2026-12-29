package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.design.LocalActivityClock
import com.kevinzonda.paseo.design.LocalDark
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.LocalPaseoPalette
import com.kevinzonda.paseo.design.activityPhase
import com.kevinzonda.paseo.design.paseoColors
import com.kevinzonda.paseo.design.rememberActivityClock
import com.kevinzonda.paseo.feature.chat.*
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
            CompositionLocalProvider(LocalActivityClock provides rememberActivityClock(), LocalMotion provides motion.value) {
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
                assertTrue("Sweep leaked at ($x, $y): ${frame[x, y]}", base[x, y] != Color.White)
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

    @Test fun toolAndCompactionSweepsOnlyBrightenTextInEveryTheme() {
        compose.mainClock.autoAdvance = false
        val marker = StreamRow(listOf(Entry("compact",
            json("type" to "compaction", "status" to "loading"), "turn", 2)))
        val mounted = mutableStateOf(true)
        compose.setContent {
            val clock = rememberActivityClock()
            if (mounted.value) Column {
                for (tone in -1..2) {
                    val colors = paseoColors(tone >= 0, tone)
                    CompositionLocalProvider(
                        LocalActivityClock provides clock, LocalDark provides (tone >= 0), LocalPaseoPalette provides colors,
                    ) {
                        Column(Modifier.width(260.dp).background(colors.background).testTag("theme$tone")) {
                            StreamToolGroup(entries.value, true, "", null) {}
                            CompactionMarker(marker, active = true)
                        }
                    }
                }
            }
        }
        try {
            val labels = (-1..2).flatMap { tone ->
                listOf(command, ui("正在压缩上下文…")).map { label ->
                    compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("theme$tone")),
                        useUnmergedTree = true)
                }
            }
            val original = labels.map { it.captureToImage().toPixelMap() }
            compose.mainClock.advanceTimeBy(640)
            labels.forEachIndexed { index, node ->
                val before = original[index]
                val after = node.captureToImage().toPixelMap()
                var brightest = 0f
                for (y in 0 until before.height) for (x in 0 until before.width) {
                    val change = after[x, y].green - before[x, y].green
                    assertTrue("Sweep $index darkened text at ($x, $y)", change >= -.01f)
                    brightest = maxOf(brightest, change)
                }
                assertTrue("No visible highlight on label $index", brightest > .08f)
            }
        } finally {
            compose.runOnUiThread { mounted.value = false }
            compose.mainClock.advanceTimeByFrame()
        }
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

    @Test fun mixedGroupShimmersWhileAnyToolRuns() {
        val read = tool(2, "running", "read")
        entries.value = listOf(tool(1, "executing"), read)
        showTools()
        val summary = compose.onNodeWithText(toolSummary(entries.value))
        summary.assert(hasStateDescription(ui("运行中") + ui("，") + ui("已收起")))
        compose.onNodeWithContentDescription(ui("运行中")).assertDoesNotExist()
        compose.runOnIdle { entries.value = listOf(tool(1, "completed"), read) }
        summary.assert(hasStateDescription(ui("运行中") + ui("，") + ui("已收起")))
        compose.onNodeWithContentDescription(ui("运行中")).assertDoesNotExist()
        compose.runOnIdle { entries.value = listOf(tool(1, "completed"), tool(2, "completed", "read")) }
        summary.assert(hasStateDescription(ui("已收起")))
    }

    @Test fun everyToolKindUsesTheLabelRatherThanASpinner() {
        showTools()
        val running = ui("运行中") + ui("，") + ui("已收起")
        for (kind in listOf("read", "search", "write", "edit", "fetch", "worktree_setup", "plan", "sub_agent", "other")) {
            compose.runOnIdle { entries.value = listOf(tool(1, "executing", kind)) }
            compose.onNode(hasStateDescription(running)).assertIsDisplayed()
            compose.onNodeWithContentDescription(ui("运行中")).assertDoesNotExist()
        }
    }

    @Test fun gapReservesTheGroupDetailLineWithoutReportingActivity() {
        compose.mainClock.autoAdvance = false
        val first = tool(1, "completed")
        entries.value = listOf(first, tool(2, "running", "read"))
        showTools()
        val header = compose.onNodeWithText(toolSummary(entries.value))
        compose.mainClock.advanceTimeBy(128)
        val height = header.fetchSemanticsNode().boundsInRoot.height
        entries.value = listOf(first, tool(2, "completed", "read"))
        compose.mainClock.advanceTimeBy(160)
        header.assert(hasStateDescription(ui("已收起")))
        val duringGap = header.fetchSemanticsNode().boundsInRoot.height
        assertTrue("Group height changed from $height to $duringGap during handoff", duringGap == height)
        compose.mainClock.advanceTimeBy(240)
        assertTrue(header.fetchSemanticsNode().boundsInRoot.height < height)
    }

    @Test fun shortGapContinuesTheSamePassButIdleHistoryDoesNotAnimate() {
        compose.mainClock.autoAdvance = false
        var phase: State<Float>? = null
        entries.value = listOf(tool(1, "completed"))
        compose.setContent {
            CompositionLocalProvider(LocalActivityClock provides rememberActivityClock()) {
                val rows = entries.value
                val sweep = rememberToolSweep(rows.any { it.toolStatus == "running" },
                    connected.value, rows.last().toolStatus == "completed")?.let { activityPhase(it) }
                SideEffect { phase = sweep }
            }
        }
        fun advance(ms: Long) {
            compose.mainClock.advanceTimeBy(ms)
            compose.waitForIdle()
        }
        advance(48)
        assertTrue(phase == null)
        entries.value = listOf(tool(1, "running"))
        advance(320)
        val clock = checkNotNull(phase)
        val first = clock.value
        assertTrue(first > 0f)
        entries.value = listOf(tool(1, "completed"))
        advance(192)
        assertTrue(phase === clock && clock.value > first)
        val middle = clock.value
        entries.value = entries.value + tool(2, "running", "read")
        advance(160)
        assertTrue(phase === clock && clock.value > middle)
        entries.value = listOf(tool(1, "completed"), tool(2, "completed", "read"))
        advance(384)
        assertTrue(phase == null)
        entries.value = entries.value + tool(3, "running")
        advance(80)
        assertTrue(phase === clock)
        entries.value = listOf(tool(3, "failed"))
        advance(32)
        assertTrue(phase == null)
        entries.value = listOf(tool(4, "running"))
        advance(64)
        entries.value = listOf(tool(4, "completed"))
        advance(64)
        assertTrue(phase != null)
        connected.value = false
        advance(32)
        assertTrue(phase == null)
    }
}
