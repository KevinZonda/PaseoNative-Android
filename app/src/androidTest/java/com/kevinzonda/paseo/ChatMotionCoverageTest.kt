package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.StreamToolGroup
import com.kevinzonda.paseo.navigation.StatusDot
import com.kevinzonda.paseo.ui.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

class ChatMotionCoverageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aCoveredToolStopsRequestingFramesAndResumesWhenRevealed() {
        compose.mainClock.autoAdvance = false
        val drawer = SidePanelState(PanelSide.Sessions)
        val row = Entry("tool:1", json("type" to "tool_call", "status" to "running",
            "detail" to json("type" to "shell", "command" to "echo hello")), "turn", 1L)
        var covered by mutableStateOf(true)
        var sample by mutableStateOf(true)
        lateinit var phase: State<Float>
        compose.setContent {
            CompositionLocalProvider(LocalActivityClock provides rememberActivityClock(), LocalMotion provides true) {
                if (sample) {
                    val time = activityPhase(ActivityCycle.Running)
                    SideEffect { phase = time }
                }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    ChatMotionCoverage(covered, drawer, constraints.maxWidth * .75f, constraints) {
                        Box(Modifier.align(Alignment.CenterStart).fillMaxWidth(.65f)) {
                            StreamToolGroup(listOf(row), true, "", null) {}
                        }
                    }
                }
            }
        }
        fun advance() {
            compose.mainClock.advanceTimeBy(96)
            compose.waitForIdle()
        }
        advance()
        sample = false
        advance()
        val stopped = phase.value
        advance()
        assertEquals(stopped, phase.value, 0f)
        covered = false
        advance()
        assertNotEquals(stopped, phase.value)
        covered = true
        advance()
        advance()
        val coveredAgain = phase.value
        advance()
        assertEquals(coveredAgain, phase.value, 0f)
    }

    @Test fun onlyACompletelyCoveredIndicatorStopsObservingTheClock() {
        compose.mainClock.autoAdvance = false
        val drawer = SidePanelState(PanelSide.Sessions)
        var modal by mutableStateOf(true)
        var alignment by mutableStateOf(Alignment.Center)
        var sample by mutableStateOf(true)
        lateinit var phase: State<Float>
        compose.setContent {
            CompositionLocalProvider(LocalActivityClock provides rememberActivityClock(), LocalMotion provides true) {
                // Keep a reference to the shared time base, then remove the test observer.
                if (sample) {
                    val time = activityPhase(ActivityCycle.Running)
                    SideEffect { phase = time }
                }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    ChatMotionCoverage(modal, drawer, constraints.maxWidth * .75f, constraints) {
                        StatusDot("running", Modifier.align(alignment), 16.dp)
                    }
                }
            }
        }
        fun advance() {
            compose.mainClock.advanceTimeBy(96)
            compose.waitForIdle()
        }
        fun checkClock(moving: Boolean) {
            advance()
            advance() // apply any visibility change reported after placement
            val before = phase.value
            advance()
            if (moving) assertNotEquals(before, phase.value) else assertEquals(before, phase.value, 0f)
        }
        advance()
        sample = false
        checkClock(false)
        alignment = Alignment.CenterEnd
        checkClock(true)
        alignment = Alignment.TopCenter
        checkClock(true)
        alignment = Alignment.Center
        checkClock(false)
        modal = false
        checkClock(true)
        modal = true
        compose.runOnIdle { drawer.drag(drawer.begin(), PanelSide.Sessions, .99f) }
        checkClock(true)
    }
}
