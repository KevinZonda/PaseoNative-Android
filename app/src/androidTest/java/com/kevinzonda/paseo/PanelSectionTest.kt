package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.host.TerminalProfiles
import com.kevinzonda.paseo.feature.provider.SettingControl
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PanelSectionTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private fun bounds(text: String) =
        compose.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()

    @Test fun profileHeadingAndEmptyStateAlignWithThePicker() {
        val title = ui("Agent 配置")
        val empty = ui("没有适用于当前会话的配置")
        val field = json("type" to "select", "label" to "Speed",
            "choices" to JSONArray().put(json("value" to "normal", "label" to "Normal")))
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false, LocalGlassLevel provides 0) {
                Sheet(ui("会话配置与功能"), {}) {
                    SettingControl(field, "normal") {}
                    SettingControl(json("type" to "toggle", "label" to "Plan",
                        "description" to "Switch Codex into planning-only collaboration mode"), false) {}
                    PanelSection(title)
                    PanelHint(empty)
                }
            }
        }
        compose.onNodeWithText(empty, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        val heading = bounds(title)
        val hint = bounds(empty)
        assertEquals(bounds("Speed").left.value, heading.left.value, 0.5f)
        assertEquals(heading.left.value, hint.left.value, 0.5f)
        assertEquals(8f, (hint.top - heading.bottom).value, 1f)
    }

    @Test fun parentPaddingIsAppliedOnceAndPageTitleKeepsItsOwnInset() {
        compose.setContent {
            if (mounted) Column(Modifier.width(300.dp).testTag("page")) {
                Section("Page")
                Panel {
                    Column(Modifier.padding(horizontal = 19.dp)) {
                        PanelSection("Usage", inset = 0.dp)
                        Hint("Tokens")
                    }
                }
            }
        }
        val left = compose.onNodeWithTag("page").getUnclippedBoundsInRoot().left
        assertEquals(6f, (bounds("Page").left - left).value, 0.5f)
        assertEquals(19f, (bounds("Usage").left - left).value, 0.5f)
        assertEquals(bounds("Tokens").left.value, bounds("Usage").left.value, 0.5f)
    }

    @Test fun terminalHeadingAlignsWithHelpText() {
        compose.setContent {
            if (mounted) Column(Modifier.width(300.dp)) {
                TerminalProfiles(emptyList(), false, {}, { _, _ -> }, {})
            }
        }
        val heading = bounds(ui("启动配置"))
        val hint = bounds(ui("进入工作区终端，打开终端列表即可选择配置。"))
        assertEquals(hint.left.value, heading.left.value, 0.5f)
    }
}
