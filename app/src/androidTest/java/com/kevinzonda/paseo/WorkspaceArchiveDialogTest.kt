package com.kevinzonda.paseo

import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.design.paseoColors
import com.kevinzonda.paseo.feature.workspace.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class WorkspaceArchiveDialogTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)
    private var submits = 0

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private fun show(managed: Boolean) {
        val workspace = json(
            "projectDisplayName" to "PaseoTUI", "name" to "main",
            "workspaceDirectory" to "C:\\Users\\Kevin\\Desktop\\BetterPaseo\\PaseoTUI",
        )
        val contents = ArchiveContents(
            projectId = "p", kind = if (managed) "worktree" else "local_checkout", local = !managed,
            sessions = setOf("a", "b"), running = emptyMap(), draftWarning = "", drafts = emptySet(),
            activeServices = false, idle = true,
        )
        val risk = if (managed) legacyArchiveRisk(json("isDirty" to true)) else WorkspaceArchiveRisk(emptyList(), false)
        val review = ArchiveReview(contents, !managed, risk, 0, false)
        compose.setContent {
            if (mounted) ArchiveWorkspaceDialog("KevinAMD", workspace, review, { mounted = false }) { submits++ }
        }
    }

    @Test fun archiveUsesDangerColorButRecheckingAFailedInspectionDoesNot() {
        var problem by mutableStateOf("")
        compose.setContent {
            if (mounted) WorkspaceArchiveLine(problem) { problem = "offline" }
        }
        fun labelColor(label: String) = mutableListOf<TextLayoutResult>().also { layouts ->
            compose.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        }.single().layoutInput.style.color

        val colors = paseoColors(false, 0)
        assertEquals(colors.error, labelColor(ui("归档整个工作区")))
        compose.onNodeWithText(ui("归档整个工作区")).performClick()
        compose.onNodeWithText("offline").assertIsDisplayed()
        assertEquals(colors.onSurface, labelColor(ui("重新检查")))
    }

    @Test fun ordinaryChatsRequireOneConfirmation() {
        show(false)
        compose.onNodeWithText(ui("将一并归档 {0} 个会话。", "2")).assertIsDisplayed()
        compose.onNodeWithText("C:\\…\\PaseoTUI", substring = true).performClick()
        compose.onNodeWithText("BetterPaseo", substring = true).assertIsDisplayed()
        compose.onNodeWithText(ui("归档")).performClick()
        compose.runOnIdle { assertEquals(1, submits) }
    }

    @Test fun cancelAfterReviewingFileLossDoesNotSubmit() {
        show(true)
        compose.onNodeWithText(ui("工作树含有未提交的改动，删除工作树会丢失这些改动。")).assertIsDisplayed()
        compose.onNodeWithText(ui("继续归档")).performClick()
        compose.onNodeWithText(ui("强制归档")).assertIsDisplayed()
        compose.onNodeWithText(ui("取消")).performClick()
        compose.runOnIdle { assertEquals(0, submits) }
    }

    @Test fun fileLossRequiresExplicitSecondAction() {
        show(true)
        compose.onNodeWithText(ui("继续归档")).performClick()
        compose.runOnIdle { assertEquals(0, submits) }
        compose.onNodeWithText(ui("强制归档")).performClick()
        compose.runOnIdle { assertEquals(1, submits) }
    }
}
