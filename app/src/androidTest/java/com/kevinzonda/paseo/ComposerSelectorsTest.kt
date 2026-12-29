package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ComposerSelectorsTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun permissionShortcutUsesRemainingWidthAndOpensItsOwnTab() {
        val provider = Json("""{"provider":"codex","defaultModeId":"safe","modes":[
            {"id":"safe","label":"Read Only"},{"id":"full-access","label":"Full Access","isUnattended":true}
        ]}""")
        val live = ComposerModel(json("currentModeId" to "full-access"), provider)
        val draft = ComposerModel(Json(), provider, json("provider" to "codex"))
        var config by mutableStateOf(live)
        var extra by mutableStateOf(0)
        var scale by mutableStateOf(1f)
        var waiting by mutableStateOf(false)
        val tabs = mutableListOf<String>()
        compose.setContent {
            if (!mounted) return@setContent
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                Row(Modifier.width(500.dp)) {
                    Spacer(Modifier.width(44.dp))
                    ComposerSelectors("codex", "GPT-6.3", config, 44.dp, false, waiting,
                        { tabs.add(it) }, Modifier.weight(1f))
                    Spacer(Modifier.width((88 + extra).dp))
                }
            }
        }
        val model = compose.onNodeWithText("GPT-6.3")
        val mode = compose.onNodeWithText("Full Access")
        model.assertIsDisplayed().performClick()
        mode.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf("model", "mode"), tabs)
            extra = 100
        }
        mode.assertDoesNotExist()
        model.assertHasClickAction()
        val shortcut = compose.onNodeWithContentDescription(ui("权限"))
        shortcut.assertIsDisplayed().assertWidthIsEqualTo(44.dp)
            .assert(hasStateDescription("Full Access")).performClick()
        compose.runOnIdle {
            assertEquals(listOf("model", "mode", "mode"), tabs)
            extra = 280 // Exactly two 44 dp targets.
        }
        model.assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("模型")).assert(hasStateDescription("GPT-6.3"))
            .assertWidthIsEqualTo(44.dp).performClick()
        shortcut.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf("model", "mode"), tabs.takeLast(2))
            waiting = true
        }
        shortcut.assertIsNotEnabled().assertHasNoClickAction()
        compose.runOnIdle { waiting = false }
        compose.runOnIdle { extra = 0; scale = 1.8f }
        mode.assertDoesNotExist()
        shortcut.assertIsDisplayed().assertHasClickAction()
        compose.runOnIdle { config = draft }
        shortcut.assert(hasStateDescription("Read Only"))
        compose.runOnIdle { scale = 1f }
        compose.onNodeWithText("Read Only").assertIsDisplayed().performClick()
        compose.runOnIdle { waiting = true }
        compose.onNodeWithText("Read Only").assertHasNoClickAction()
        compose.runOnIdle { config = ComposerModel(Json(), null) }
        compose.onNodeWithContentDescription(ui("权限")).assertDoesNotExist()
    }
}
