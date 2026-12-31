package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.feature.files.DocumentPreviewState
import com.kevinzonda.paseo.feature.files.DocumentViewer
import com.kevinzonda.paseo.feature.media.MarkdownFilePreview
import org.junit.After
import org.junit.Rule
import org.junit.Test

class MarkdownDocumentTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private fun awaitText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    @Test fun rendersByDefaultAndKeepsMarkdownInFullscreenAfterViewingSource() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val source = "# Markdown heading"
        compose.setContent {
            if (mounted) DocumentViewer(
                source, "intro.md", state = remember { DocumentPreviewState() },
                previewContent = { MarkdownFilePreview(model, "docs/intro.md", source) },
            )
        }
        awaitText("Markdown heading")
        compose.onNodeWithText(source).assertDoesNotExist()
        compose.onNodeWithText(ui("源码")).performClick()
        awaitText(source)
        compose.onNodeWithText(ui("预览")).performClick()
        awaitText("Markdown heading")
        compose.onNodeWithContentDescription(ui("全屏预览")).performClick()
        compose.onNodeWithContentDescription(ui("退出全屏")).assertIsDisplayed()
        awaitText("Markdown heading")
        compose.onNodeWithContentDescription(ui("退出全屏")).performClick()
        awaitText("Markdown heading")
    }
}
