package com.kevinzonda.paseo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.design.I
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.navigation.IslandAction
import com.kevinzonda.paseo.navigation.NavigationIsland
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NavigationIslandTest {
    @get:Rule val compose = createComposeRule()

    private var clicks = 0
    private val visible = mutableStateOf(true)

    // Dispose the Android springs on the main thread before the test dispatcher shuts down.
    @After fun removeIsland() {
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
    }

    private fun showIsland(motion: Boolean) {
        compose.setContent {
            if (visible.value) CompositionLocalProvider(LocalMotion provides motion) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    NavigationIsland(rememberCouiBackdrop(), level = 0) {
                        IslandAction(I.Search, "search") { clicks++ }
                        IslandAction(I.Settings, "settings") { clicks++ }
                    }
                }
            }
        }
    }

    @Test fun dragMovesBothActionsAndSpringsBackWithoutClicking() {
        showIsland(motion = true)
        val search = compose.onNodeWithContentDescription("search")
        val settings = compose.onNodeWithContentDescription("settings")
        fun bounds() = settings.fetchSemanticsNode().boundsInRoot
        val rest = bounds()
        search.performTouchInput { down(center) }
        // The untouched action moves only if the shared surface transforms.
        compose.waitUntil(3000) { abs(bounds().width - rest.width) > 1f }
        // Both icons are vertically centered, so scaling cannot mask a vertical drag.
        search.performTouchInput { moveBy(Offset(0f, height.toFloat())) }
        compose.waitUntil(3000) { bounds().center.y > rest.center.y + 1f }
        search.performTouchInput {
            moveTo(center)
            up()
        }
        compose.waitUntil(3000) {
            abs(bounds().width - rest.width) < 1f && abs(bounds().center.y - rest.center.y) < 1f
        }
        compose.runOnIdle { assertEquals(0, clicks) }
        search.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun reducedMotionKeepsButtonsStillAndClickable() {
        showIsland(motion = false)
        val search = compose.onNodeWithContentDescription("search")
        val settings = compose.onNodeWithContentDescription("settings")
        val rest = settings.fetchSemanticsNode().boundsInRoot
        search.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(200)
        assertEquals(rest, settings.fetchSemanticsNode().boundsInRoot)
        search.performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }
}
