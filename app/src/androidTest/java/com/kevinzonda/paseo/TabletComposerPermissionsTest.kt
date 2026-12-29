package com.kevinzonda.paseo

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.composer.ComposerModel
import com.kevinzonda.paseo.feature.composer.ComposerSelectors
import com.kevinzonda.paseo.navigation.LocalWorkspaceLayout
import com.kevinzonda.paseo.navigation.WorkspaceLayout
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Rule
import org.junit.Test

class TabletComposerPermissionsTest {
    @get:Rule val compose = createComposeRule()

    private var visible by mutableStateOf(true)

    @After fun disposeControls() {
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
    }

    @Test fun permissionKeepsItsOwnTargetWhenTabletColumnShrinks() {
        val provider = Json("""{"modes":[{"id":"full-access","label":"Full Access"}]}""")
        val config = ComposerModel(json("currentModeId" to "full-access"), provider)
        var layout by mutableStateOf(WorkspaceLayout(navigation = 268))
        var width by mutableIntStateOf(140)
        var scale by mutableFloatStateOf(1f)
        var waiting by mutableStateOf(false)
        val tabs = mutableListOf<String>()
        compose.setContent {
            if (visible) CompositionLocalProvider(
                LocalWorkspaceLayout provides layout,
                LocalDensity provides Density(1f, scale),
            ) {
                ComposerSelectors("codex", "GPT", config, 44.dp, false, waiting,
                    { tabs.add(it) }, Modifier.width(width.dp))
            }
        }
        val shield = compose.onNodeWithContentDescription(ui("权限"))
        val label = compose.onNodeWithText("Full Access")
        label.assertDoesNotExist()
        compose.onNodeWithText("GPT").assertIsDisplayed().performClick()
        shield.assertIsDisplayed().assert(hasStateDescription("Full Access"))
            .assertWidthIsEqualTo(44.dp).performClick()
        compose.runOnIdle {
            assertEquals(listOf("model", "mode"), tabs)
            waiting = true
        }
        shield.assertIsNotEnabled().assertHasNoClickAction()
        compose.runOnIdle { waiting = false; width = 340 }
        label.assertIsDisplayed().assertHasClickAction()
        compose.runOnIdle { scale = 1.8f }
        label.assertDoesNotExist()
        shield.assertIsDisplayed().assertHasClickAction()
        compose.runOnIdle { layout = WorkspaceLayout() }
        shield.assertIsDisplayed().assertHasClickAction()
        compose.runOnIdle { width = 87 }
        shield.assertDoesNotExist()
    }
}
