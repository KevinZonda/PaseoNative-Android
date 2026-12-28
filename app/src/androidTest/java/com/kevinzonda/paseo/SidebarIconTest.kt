package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.preference.AppearanceSettings
import com.kevinzonda.paseo.core.storage.Storage
import com.kevinzonda.paseo.feature.workspace.*
import com.kevinzonda.paseo.navigation.*
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SidebarIconTest {
    @get:Rule val compose = createComposeRule()

    @Test fun choicePersistsAndAppliesToCollapsedOpenAndHistoricalSessions() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val prefs = Storage(app).prefs
        val saved = prefs.all["sidebarProviderIcons"] as? Boolean
        val section = NavigationWorkspace(
            json("id" to "w", "title" to "Repo"),
            listOf(
                json("id" to "a", "title" to "Current", "provider" to "codex", "status" to "running"),
                json("id" to "b", "title" to "Older", "provider" to "claude"),
            ),
        )
        val summary = workspaceSummary(section, WorkspaceGroup().select(WorkspaceTab(TabKind.Agent, "a")))
        var mounted by mutableStateOf(true)
        var expanded by mutableStateOf(false)
        try {
            prefs.edit().remove("sidebarProviderIcons").apply()
            val model = compose.runOnIdle { PaseoModel(app) }
            compose.setContent {
                if (mounted) LazyColumn {
                    item { SidebarIconSetting(model) }
                    workspaceRows(
                        section, summary, grouped = false, expanded = expanded, selected = true,
                        online = false, closing = null, toggle = { expanded = !expanded }, switch = {},
                        draftActions = {}, open = {}, more = {}, create = {}, showProvider = model.sidebarProviderIcons,
                    )
                }
            }
            val provider = compose.onNodeWithText(ui("供应商图标"))
            val progress = compose.onNodeWithText(ui("进度图标"))
            val current = compose.onNodeWithContentDescription("Codex", useUnmergedTree = true)
            val older = compose.onNodeWithContentDescription("Claude", useUnmergedTree = true)
            val running = compose.onNode(hasStateDescription(ui("运行中")) and !hasClickAction(), useUnmergedTree = true)
            provider.assertIsSelected()
            current.assertIsDisplayed()
            running.assertWidthIsEqualTo(9.dp)
            compose.onNodeWithText("Current").performClick()
            current.assertIsDisplayed()
            older.assertIsDisplayed()
            progress.performClick().assertIsSelected()
            assertFalse(AppearanceSettings(prefs).sidebarProviderIcons)
            current.assertDoesNotExist()
            older.assertDoesNotExist()
            running.assertWidthIsEqualTo(16.dp)
            provider.performClick().assertIsSelected()
            assertTrue(AppearanceSettings(prefs).sidebarProviderIcons)
            current.assertIsDisplayed()
            older.assertIsDisplayed()
        } finally {
            compose.runOnIdle { mounted = false }
            compose.waitForIdle()
            if (saved == null) prefs.edit().remove("sidebarProviderIcons").apply()
            else prefs.edit().putBoolean("sidebarProviderIcons", saved).apply()
        }
    }
}
