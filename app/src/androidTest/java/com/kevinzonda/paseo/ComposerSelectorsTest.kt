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

    @Test fun modelAndEffortStayTogetherAndYieldToTheFullModelName() {
        val provider = Json("""{"models":[{"id":"astra","label":"GPT-6.3-Astra","thinkingOptions":[
            {"id":"low","label":"Low"},{"id":"high","label":"High"}
        ]}],"modes":[{"id":"full-access","label":"Full Access"}]}""")
        val agent = json("model" to "astra", "currentModeId" to "full-access",
            "effectiveThinkingOptionId" to "high", "thinkingOptionId" to "low")
        var config by mutableStateOf(ComposerModel(agent, provider))
        var width by mutableIntStateOf(480)
        val tabs = mutableListOf<String>()
        compose.setContent {
            if (!mounted) return@setContent
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                ComposerSelectors("codex", config.label, config, 44.dp, false, false,
                    { tabs.add(it) }, Modifier.width(width.dp))
            }
        }
        val model = compose.onNodeWithText("GPT-6.3-Astra")
        val effort = compose.onNodeWithText(ui("高"))
        val permission = compose.onNodeWithText("Full Access")
        model.assertIsDisplayed()
        fun trailingSpace(button: SemanticsNodeInteraction, lastLabel: String): Float {
            val text = compose.onNodeWithText(lastLabel, useUnmergedTree = true).fetchSemanticsNode()
            return button.fetchSemanticsNode().boundsInRoot.right - text.boundsInRoot.right
        }
        // Wide selectors both have a 16 dp chevron and 3 dp of trailing padding.
        assertEquals(19f, trailingSpace(model, ui("高")), 1f)
        assertEquals(19f, trailingSpace(permission, "Full Access"), 1f)
        effort.assertIsDisplayed().performClick()
        permission.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf("model", "mode"), tabs)
            width = 265
        }
        permission.assertDoesNotExist()
        effort.assertIsDisplayed()
        val shield = compose.onNodeWithContentDescription(ui("权限"))
        val group = model.fetchSemanticsNode().boundsInRoot
        assertEquals(3f, trailingSpace(model, ui("高")), 1f)
        assertEquals(group.right, shield.fetchSemanticsNode().boundsInRoot.left, 1f)
        compose.runOnIdle { width = group.width.toInt() + 44 - 2 }
        effort.assertDoesNotExist()
        model.assertIsDisplayed().assertHasClickAction()
        shield.assertWidthIsEqualTo(44.dp).performClick()
        compose.runOnIdle {
            width = 480
            config = ComposerModel(agent, provider, json("model" to "astra", "thinkingOptionId" to "unknown"))
        }
        effort.assertDoesNotExist()
        compose.onNodeWithText("unknown").assertDoesNotExist()
        model.assertIsDisplayed()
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
