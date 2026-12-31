package com.kevinzonda.paseo

import android.app.Application
import android.graphics.Bitmap
import android.util.Base64
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.media.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Rule
import org.junit.Test

class ImageViewerSessionTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun dismissPreview() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun openingEarlierPagesAndRemountingViewerPreserveSelectionAndZoom() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val bitmap = Bitmap.createBitmap(96, 48, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        bitmap.recycle()
        val local = json("data" to Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP), "mimeType" to "image/png")
        val first = ImageTile(resolveRichTarget("./first.png", "/repo"), "First", local = local)
        val second = ImageTile(resolveRichTarget("./second.png", "/repo"), "Second", local = local)
        val more = CompletableDeferred<List<ImageTile>>()
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false) {
                ImageViewerHost(model)
            }
        }
        fun waitForZoom(percent: String) {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription(ui("适应屏幕")).fetchSemanticsNodes().any {
                    it.config[SemanticsProperties.StateDescription] == percent
                }
            }
        }
        compose.runOnIdle { model.openImageViewer(listOf(second), second) { more.await() } }
        waitForZoom("100%")
        compose.onNodeWithContentDescription(ui("放大")).performClick()
        waitForZoom("200%")
        compose.runOnIdle { more.complete(listOf(first, second)) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("2 / 2").fetchSemanticsNodes().isNotEmpty() }
        waitForZoom("200%")
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
        compose.runOnIdle { mounted = true }
        waitForZoom("200%")
        compose.onNodeWithText("2 / 2").assertIsDisplayed()
        compose.onNodeWithText("Second").assertIsDisplayed()
        compose.runOnIdle { model.rich.closeViewer() }
        compose.onNodeWithText("Second").assertDoesNotExist()
    }
}
