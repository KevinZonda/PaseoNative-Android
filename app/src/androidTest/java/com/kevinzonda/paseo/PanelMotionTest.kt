package com.kevinzonda.paseo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.sheetBodyHeight
import com.kevinzonda.paseo.navigation.BackMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PanelMotionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun sheetResizesThroughIntermediateFramesAndPausesForBack() {
        val back = BackMotion()
        var expanded by mutableStateOf(false)
        var motion by mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides motion) {
                Box(
                    Modifier.testTag("sheet").sheetBodyHeight(back, true)
                        .size(160.dp, if (expanded) 160.dp else 60.dp)
                )
            }
        }
        val sheet = compose.onNodeWithTag("sheet")
        sheet.assertHeightIsEqualTo(60.dp)
        fun height() = sheet.fetchSemanticsNode().size.height
        val start = height()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { expanded = true }
        compose.mainClock.advanceTimeBy(100)
        val halfway = height()
        compose.runOnIdle { back.update(.45f, false) }
        compose.mainClock.advanceTimeBy(48)
        val fixed = height()
        compose.mainClock.advanceTimeBy(300)
        assertEquals(fixed, height())
        compose.runOnIdle { back.reset() }
        compose.mainClock.advanceTimeBy(360)
        sheet.assertHeightIsEqualTo(160.dp)
        assertTrue("Expected an intermediate height, got $halfway", halfway > start && halfway < height())
        compose.runOnIdle { motion = false; expanded = false }
        compose.mainClock.advanceTimeBy(32)
        sheet.assertHeightIsEqualTo(60.dp)
    }
}
