package com.kevinzonda.paseo

import android.graphics.pdf.PdfDocument
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kevinzonda.paseo.core.protocol.DeviceInvite
import com.kevinzonda.paseo.feature.host.ShareDeviceInvite
import com.kevinzonda.paseo.feature.media.RichMediaPdf
import com.kevinzonda.paseo.feature.media.RichMediaPlayer
import com.kevinzonda.paseo.navigation.LocalWorkspaceInsets
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PreviewContinuityTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    @After fun dismiss() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private fun state(value: Lifecycle.State) {
        compose.runOnIdle { owner.lifecycle.currentState = value }
        compose.waitForIdle()
    }

    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun stoppedPdfReleasesItsPageAndRendersTheSamePageAtTheSameZoom() {
        val output = ByteArrayOutputStream()
        val pdf = PdfDocument()
        try {
            for (page in 1..2) pdf.finishPage(pdf.startPage(PdfDocument.PageInfo.Builder(100, 150, page).create()))
            pdf.writeTo(output)
        } finally {
            pdf.close()
        }
        val bytes = output.toByteArray()
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                RichMediaPdf(bytes, "Example") { error(it) }
            }
        }
        state(Lifecycle.State.RESUMED)
        await(hasContentDescription(ui("第 {0} 页，共 {1} 页", 1, 2)))
        compose.onNodeWithContentDescription(ui("下一页")).performClick()
        val second = hasContentDescription(ui("第 {0} 页，共 {1} 页", 2, 2))
        await(second)
        compose.onNodeWithContentDescription(ui("放大")).performClick()
        state(Lifecycle.State.CREATED)
        await(hasText(ui("正在渲染第 {0} 页…", 2)))
        state(Lifecycle.State.RESUMED)
        await(second)
        compose.onNodeWithText("125%").assertIsDisplayed()
    }

    @Test fun audioResumesPausedAtTheSelectedPosition() {
        // Four seconds of mono, 16-bit PCM silence.
        val size = 4 * 8000 * 2
        val wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(size)
        }.array()
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                RichMediaPlayer(wav, "Example", false) { error(it) }
            }
        }
        state(Lifecycle.State.RESUMED)
        val slider = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        await(slider)
        compose.onNode(slider).performSemanticsAction(SemanticsActions.SetProgress) { it(.5f) }
        val halfway = hasText("0:02 / 0:04")
        await(halfway)
        state(Lifecycle.State.CREATED)
        state(Lifecycle.State.RESUMED)
        await(halfway)
        compose.onNodeWithContentDescription(ui("播放")).assertIsDisplayed()
    }

    @Test fun secureInviteFollowsTheSelectedPaneWhenTheFoldMoves() {
        val invite = DeviceInvite("test", Instant.now().plusSeconds(300), "tcp://example.test/?", "test")
        var right by mutableStateOf(false)
        var split = 0
        compose.setContent {
            if (mounted) BoxWithConstraints(Modifier.fillMaxSize()) {
                split = constraints.maxWidth / 2
                val insets = if (right) WindowInsets(left = split) else WindowInsets(right = split)
                CompositionLocalProvider(LocalWorkspaceInsets provides insets) {
                    ShareDeviceInvite(invite) { mounted = false }
                }
            }
        }
        val code = hasContentDescription(ui("邀请二维码"))
        await(code)
        val node = compose.onNode(code)
        assertTrue(node.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.right <= split)
        compose.runOnIdle { right = true }
        assertTrue(node.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left >= split)
    }
}
