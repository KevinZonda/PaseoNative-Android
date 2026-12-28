package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.design.LocalGlassLevel
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.host.TerminalProfiles
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TerminalProfilesTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)
    private val profiles = listOf("Bash", "PowerShell Developer", "OpenCode").map {
        json("name" to it, "command" to if (it == "PowerShell Developer")
            "C:/Program Files/PowerShell/7/pwsh.exe" else it.lowercase())
    }

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun editRowAndOverflowAreIndependentAndRespectReorderBounds() {
        var edited = -1
        var moved = -1 to -1
        var removed = -1
        var editable by mutableStateOf(true)
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false, LocalGlassLevel provides 0) {
                Column(Modifier.width(328.dp)) {
                    TerminalProfiles(profiles, editable, { edited = it }, { a, b -> moved = a to b }, { removed = it })
                }
            }
        }
        fun more(title: String) = compose.onNodeWithContentDescription(ui("{0} 的更多操作", title))
        fun menu(label: String) = compose.onNodeWithText(ui(label))
        fun open(title: String) {
            more(title).performTouchInput { click() }
            compose.waitUntil(3000) { compose.onAllNodesWithText(ui("编辑")).fetchSemanticsNodes().isNotEmpty() }
        }
        val label = compose.onNodeWithText("PowerShell Developer")
        val button = more("PowerShell Developer").getUnclippedBoundsInRoot()
        val title = label.getUnclippedBoundsInRoot()
        assertTrue(button.top < title.bottom && button.bottom > title.top)
        menu("删除").assertDoesNotExist()
        open("Bash")
        menu("上移").assertDoesNotExist()
        menu("下移").performClick()
        compose.runOnIdle { assertEquals(0 to 1, moved); assertEquals(-1, edited) }
        open("OpenCode")
        menu("下移").assertDoesNotExist()
        menu("上移").performClick()
        compose.runOnIdle { assertEquals(2 to 1, moved) }
        open("PowerShell Developer")
        menu("删除").performClick()
        compose.runOnIdle { assertEquals(1, removed); assertEquals(-1, edited) }
        label.performClick()
        compose.runOnIdle { assertEquals(1, edited); editable = false }
        more("Bash").assertDoesNotExist()
        compose.onNodeWithText("Bash").assertHasNoClickAction()
        menu("添加启动配置").assertDoesNotExist()
    }
}
