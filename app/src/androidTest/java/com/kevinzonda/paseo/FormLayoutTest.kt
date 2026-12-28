package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.host.PairingToolbar
import com.kevinzonda.paseo.navigation.IslandAction
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FormLayoutTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun wideFormsCenterTheirContentAndNestedSegmentsRespectItsEdges() {
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false) {
                Box(Modifier.requiredWidth(1280.dp).testTag("window")) {
                    Form {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            Box(Modifier.fillMaxWidth().height(1.dp).testTag("field"))
                            SelectRow("Period", listOf("Interval", "Cron"), 0, inset = 0.dp) {}
                        }
                    }
                }
            }
        }
        val window = compose.onNodeWithTag("window").getUnclippedBoundsInRoot()
        val field = compose.onNodeWithTag("field").getUnclippedBoundsInRoot()
        val label = compose.onNodeWithText("Period").getUnclippedBoundsInRoot()
        assertEquals(696f, (field.right - field.left).value, 1f)
        assertEquals((window.right - field.right).value, (field.left - window.left).value, 1f)
        assertEquals(field.left.value, label.left.value, 1f)
    }

    @Test fun longDisclosureSharesTheTitleColumnWithoutEllipsis() {
        val detail = "Network images may use data and expose your IP address. ".repeat(3)
        compose.setContent {
            if (mounted) Box(Modifier.width(300.dp)) {
                Line(I.Image, "Preview", detail, unlimitedSubtitle = true, end = { Spacer(Modifier.width(48.dp)) })
            }
        }
        val title = compose.onNodeWithText("Preview").getUnclippedBoundsInRoot()
        val subtitle = compose.onNodeWithText(detail)
        assertEquals(title.left, subtitle.getUnclippedBoundsInRoot().left)
        val results = mutableListOf<TextLayoutResult>()
        subtitle.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertTrue(layout.lineCount > 3)
        assertEquals(detail.length, layout.getLineEnd(layout.lineCount - 1))
    }

    @Test fun pairingTitleAndBothActionsShareTheSameCenter() {
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false, LocalGlassLevel provides 0) {
                PairingToolbar("Scan", {}) { IslandAction(I.Bolt, "Torch") {} }
            }
        }
        val title = compose.onNodeWithText("Scan").fetchSemanticsNode().boundsInRoot.center.y
        for (label in listOf(ui("关闭"), "Torch")) {
            val icon = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot.center.y
            assertEquals(title, icon, 1f)
        }
    }
}
