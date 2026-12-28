package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.navigation.navigationRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class NavigationMotionTest {
    @get:Rule val compose = createComposeRule()
    private val expanded = mutableStateOf(true)

    private fun tree(motion: Boolean) {
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides motion) {
                LazyColumn(Modifier.size(225.dp, 240.dp)) {
                    item("folder") { Spacer(Modifier.navigationRow(this).size(40.dp).testTag("folder")) }
                    if (expanded.value) {
                        item("child") { Spacer(Modifier.navigationRow(this).size(40.dp).testTag("child")) }
                    }
                    item("next") { Spacer(Modifier.navigationRow(this).size(40.dp).testTag("next")) }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun y(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top

    @Test fun siblingMovesThroughIntermediatePositionAndCanReverse() {
        tree(true)
        val header = y("folder")
        val end = y("child")
        val start = y("next")
        compose.runOnIdle { expanded.value = false }
        compose.mainClock.advanceTimeBy(112)
        val middle = y("next")
        assertTrue("Sibling jumped from $start to $middle, target $end", middle > end && middle < start)
        assertEquals(header, y("folder"), 1f)
        compose.runOnIdle { expanded.value = true }
        compose.mainClock.advanceTimeBy(650)
        assertEquals(start, y("next"), 1f)
    }

    @Test fun reducedMotionClosesWithoutPlacementAnimation() {
        tree(false)
        val end = y("child")
        compose.runOnIdle { expanded.value = false }
        compose.mainClock.advanceTimeBy(48)
        assertEquals(end, y("next"), 1f)
    }
}
