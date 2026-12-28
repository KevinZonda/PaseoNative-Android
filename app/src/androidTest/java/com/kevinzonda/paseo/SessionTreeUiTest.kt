package com.kevinzonda.paseo

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.workspace.*
import com.kevinzonda.paseo.navigation.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SessionTreeUiTest {
    @get:Rule val compose = createComposeRule()
    private val events = mutableListOf<String>()
    private val mounted = mutableStateOf(true)

    // Dispose COUI's press animations on the UI thread before the test dispatcher shuts down.
    @After fun dispose() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
    }

    private fun show() {
        val labels = json("paseo.parent-server-id" to "host", "paseo.parent-agent-id" to "parent")
        val section = NavigationWorkspace(
            json("id" to "w", "title" to "Workspace"),
            listOf(
                json("id" to "new", "workspaceId" to "w", "title" to "Review", "labels" to labels),
                json("id" to "parent", "workspaceId" to "w", "title" to "Parent"),
                json("id" to "other", "workspaceId" to "w", "title" to "Other"),
                json("id" to "old", "workspaceId" to "w", "title" to "Build", "labels" to labels),
            ),
        )
        // Moving an open child under a parent from history changes both rows' indices.
        val saved = WorkspaceGroup()
            .select(WorkspaceTab(TabKind.Agent, "old"))
            .select(WorkspaceTab(TabKind.Draft, "draft", "Notes"))
            .select(WorkspaceTab(TabKind.Agent, "other"))
        val summary = workspaceSummary(section, saved, serverId = "host")
        val expanded = mutableStateOf(emptySet<String>())
        compose.setContent {
            if (!mounted.value) return@setContent
            CompositionLocalProvider(LocalMotion provides false) {
                val parents = expanded.value
                LazyColumn {
                    workspaceRows(
                        section, summary, grouped = true, expanded = true, selected = true,
                        online = true, closing = null, toggle = { events.add("workspace") },
                        switch = { events.add("switch ${it.id}") },
                        draftActions = { events.add("draft ${it.id}") },
                        open = { events.add("open ${it.id}") },
                        more = { events.add("menu ${it?.id}") },
                        create = { events.add("create") },
                        expandedParents = parents,
                        toggleParent = { id ->
                            expanded.value = if (id in parents) parents - id else parents + id
                        },
                    )
                }
            }
        }
    }

    private fun toggle(expand: Boolean) {
        val action = if (expand) ui("展开子代理（{0}）", 2) else ui("收起子代理（{0}）", 2)
        compose.onNodeWithContentDescription(action).performTouchInput { click() }
    }

    @Test fun parentOpensIndependentlyAndDisclosureOnlyTogglesItsChildren() {
        show()
        compose.onNodeWithText("Other").assertIsSelected()
        compose.onNodeWithText("Notes").assertIsDisplayed()
        compose.onNodeWithText("Review").assertDoesNotExist()
        compose.onNodeWithText("Build").assertDoesNotExist()
        compose.onNodeWithText("Parent").performTouchInput { click() }
        compose.onNodeWithText("Review").assertDoesNotExist()
        toggle(true)
        compose.onNodeWithText("Review").assertIsDisplayed()
        compose.onNodeWithText("Build").assertIsDisplayed()
        toggle(false)
        compose.onNodeWithText("Review").assertDoesNotExist()
        compose.onNodeWithText("Build").assertDoesNotExist()
        compose.onNodeWithText("Other").assertIsSelected()
        compose.onNodeWithText("Notes").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("open parent"), events) }
    }

    @Test fun nestedRowsKeepTheirOwnOpenSwitchAndLongPressActions() {
        show()
        toggle(true)
        compose.onNodeWithText("Build").performClick()
        compose.onNodeWithText("Review").performTouchInput { longClick() }
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Parent").performTouchInput { longClick() }
        compose.onNodeWithText("Notes").performTouchInput { longClick() }
        compose.onNodeWithText("Other").performClick()
        compose.runOnIdle {
            assertEquals(
                listOf("switch old", "menu new", "open new", "menu parent", "draft draft", "switch other"),
                events,
            )
        }
    }
}
