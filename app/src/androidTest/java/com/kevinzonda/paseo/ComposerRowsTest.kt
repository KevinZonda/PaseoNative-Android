package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.chat.ChatSurface
import com.kevinzonda.paseo.feature.chat.ChatViewport
import com.kevinzonda.paseo.feature.chat.Entry
import com.kevinzonda.paseo.feature.chat.chatEntries
import com.kevinzonda.paseo.feature.composer.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ComposerRowsTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)

    @After fun dispose() {
        // Dispose COUI press springs on the UI thread even after an assertion failure.
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun attachmentUploadAndSendKeepTheTrayAndOnlySpinTheButton() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val file = PendingFile.Document("draft.txt", "text/plain", "test", byteArrayOf())
        val files = mutableStateListOf<PendingFile>(file)
        var waiting by mutableStateOf(false)
        var uploading by mutableStateOf(false)
        compose.setContent {
            if (!mounted) return@setContent
            var editor by remember { mutableStateOf(TextFieldValue("draft")) }
            ComposerSurface(
                model, rememberCouiBackdrop(), Modifier.width(340.dp).testTag("composer"),
                rememberComposerInput("chat"), editor, { editor = it }, files, "codex", "",
                online = false, waiting = waiting, current = { true }, openModel = {}, cwd = "",
                viewport = ChatViewport(680.dp, 0.dp, 60.dp, keyboard = false),
                agentId = "chat", stopTask = {}, uploading = uploading,
            ) { size, _, _ ->
                val action = composerAction(waiting, true, hasComposerInput(editor.text, files), "queue")
                ComposerSendButton(action, size, null, singleRow = false) {}
            }
        }
        val tray = compose.onNodeWithText(ui("{0} 个附件", 1))
        tray.performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(file.name).assertIsDisplayed()
        val dock = compose.onNodeWithTag("composer")
        val initial = dock.getUnclippedBoundsInRoot()
        val draft = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        val preview = tray.assertIsDisplayed().getUnclippedBoundsInRoot()
        val spinner = SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate,
        )
        for (upload in listOf(true, false)) {
            compose.runOnIdle { uploading = upload; waiting = true }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithContentDescription(ComposerAction.BUSY.label).assertIsDisplayed().assertIsNotEnabled()
            compose.onAllNodes(spinner, useUnmergedTree = true).assertCountEquals(1)
            compose.onNodeWithText(ui("正在发送")).assertDoesNotExist()
            compose.onNodeWithText(ui("正在处理附件…")).assertDoesNotExist()
            compose.onNodeWithText(file.name).assertIsDisplayed()
            compose.onNode(hasSetTextAction()).assertTextEquals("draft")
            assertEquals(preview, tray.getUnclippedBoundsInRoot())
            assertEquals(draft, compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot())
            assertEquals(initial, dock.getUnclippedBoundsInRoot())
        }
    }

    @Test fun onlyFailureShowsAReceiptAndRetry() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val delivery = ComposerDelivery()
        compose.setContent { if (mounted) DeliveryFailure(model, delivery, true) {} }
        for (mode in listOf(ComposerAction.SEND, ComposerAction.STEER, ComposerAction.QUEUE)) {
            val attempt = compose.runOnIdle { delivery.begin(mode, "draft", emptyList(), null) }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onAllNodes(hasText("", substring = true)).assertCountEquals(0)
            compose.runOnIdle { delivery.clear(attempt) }
            compose.onAllNodes(hasText("", substring = true)).assertCountEquals(0)
        }
        compose.runOnIdle {
            delivery.fail(delivery.begin(ComposerAction.SEND, "draft", emptyList(), null))
        }
        compose.onNodeWithText(ui("发送未确认")).assertIsDisplayed()
        compose.onNodeWithText(ui("重试")).assertIsDisplayed().assertHasClickAction()
    }

    @Test fun earlyEchoWaitsForItsOwnReceiptWithABoundedFallback() {
        val row = Entry("prompt", json("type" to "user_message", "clientMessageId" to "mine"), "t", 1)
        var key by mutableStateOf<String?>("mine")
        var entries by mutableStateOf(listOf<Entry>())
        var visible = listOf<Entry>()
        compose.setContent { visible = chatEntries(entries, key) }
        compose.mainClock.autoAdvance = false
        try {
            fun frame() {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
            compose.runOnUiThread { entries = listOf(row) }
            frame()
            assertTrue(visible.isEmpty())
            compose.runOnUiThread { key = null }
            frame()
            assertEquals(entries, visible)
            compose.runOnUiThread { key = "other" }
            frame()
            assertEquals(entries, visible)
            compose.runOnUiThread {
                entries = entries + row.copy(id = "second", item = json("type" to "user_message", "messageId" to "other"))
            }
            frame()
            assertEquals(listOf(row), visible)
            compose.mainClock.advanceTimeBy(300)
            frame()
            assertEquals(entries, visible)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun firstSentFrameUsesTheCollapsedEditorInset() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        var editor by mutableStateOf(TextFieldValue("one\ntwo\nthree\nfour\nfive"))
        var running by mutableStateOf(false)
        var mounted by mutableStateOf(true)
        lateinit var input: ComposerInput
        var draftInset = 0
        val sentInsets = mutableListOf<Int>()
        compose.setContent {
            if (!mounted) return@setContent
            input = rememberComposerInput("chat")
            ChatSurface(composer = { viewport, modifier ->
                ComposerSurface(
                    model, rememberCouiBackdrop(), modifier, input, editor, { editor = it },
                    remember { mutableStateListOf() }, "", "",
                    online = false, waiting = false, current = { true }, openModel = {}, cwd = "",
                    viewport = viewport, agentId = "chat", stopTask = if (running) ({}) else null,
                ) { size, _, _ -> Spacer(Modifier.size(size)) }
            }) { _, inset ->
                if (editor.text.isEmpty()) {
                    Spacer(Modifier.height(inset).drawBehind { sentInsets.add(size.height.toInt()) })
                } else {
                    Spacer(Modifier.height(inset).drawBehind { draftInset = size.height.toInt() })
                }
            }
        }
        compose.runOnIdle {
            input.justSent = true
            editor = TextFieldValue()
        }
        compose.runOnIdle { running = true }
        compose.runOnIdle { running = false }
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
        assertTrue("Unexpected inset changes after send: $sentInsets", sentInsets.distinct().size == 1)
        assertTrue("Draft: $draftInset; sent: $sentInsets", sentInsets.first() < draftInset)
        assertTrue(!input.justSent)
    }

    @Test fun stopIsSeparatedFromExpandAndDisabledWhileStopping() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        var mounted by mutableStateOf(true)
        var stopping by mutableStateOf(false)
        var requests = 0
        compose.setContent {
            if (mounted) ComposerSurface(
                model, rememberCouiBackdrop(), Modifier.width(340.dp), rememberComposerInput("chat"),
                TextFieldValue("draft"), {}, remember { mutableStateListOf() }, "", "",
                online = false, waiting = false, current = { true }, openModel = {}, cwd = "",
                viewport = ChatViewport(600.dp, 0.dp, 60.dp, keyboard = false),
                stopTask = { requests++; stopping = true }, stopping = stopping,
            ) { size, _, _ -> Spacer(Modifier.size(size)) }
        }
        val stop = compose.onNodeWithContentDescription(ComposerAction.STOP.label)
        val expand = compose.onNodeWithContentDescription(ui("展开输入框"))
        val gap = expand.getUnclippedBoundsInRoot().left - stop.getUnclippedBoundsInRoot().right
        assertTrue(gap >= 11.dp)
        stop.performClick()
        compose.onNodeWithContentDescription(ui("正在停止…")).assertIsNotEnabled()
            .performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, requests)
            stopping = false
        }
        stop.assertIsEnabled()
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun landscapeEditorKeepsTypingSpaceWithEveryAction() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val files = mutableStateListOf<PendingFile>(PendingFile.Photo("draft.png", "image/png", ""))
        var mounted by mutableStateOf(true)
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalDensity provides Density(1f)) {
                ComposerSurface(
                    model, rememberCouiBackdrop(), Modifier.width(448.dp), rememberComposerInput("chat"),
                    TextFieldValue("draft"), {}, files, "", "",
                    online = false, waiting = false, current = { true }, openModel = {}, cwd = "",
                    viewport = ChatViewport(180.dp, 0.dp, 60.dp, keyboard = true),
                    stopTask = {}, jump = {}, pendingCount = 2,
                ) { size, narrow, _ ->
                    if (!narrow) {
                        Spacer(Modifier.size(88.dp, size)) // send mode selector
                        Spacer(Modifier.size(size)) // context meter
                    }
                    Spacer(Modifier.size(size)) // dictation
                    ComposerSendButton(ComposerAction.QUEUE, size, null, singleRow = true) {}
                }
            }
        }
        compose.onNode(hasSetTextAction()).assertWidthIsAtLeast(96.dp)
        compose.onNodeWithContentDescription(ui("待处理 {0}", "2")).assertIsDisplayed()
        compose.onNodeWithContentDescription(ComposerAction.STOP.label).assertIsDisplayed()
        compose.onNodeWithContentDescription(ComposerAction.QUEUE.label).assertIsDisplayed()
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun stopAndSendAreSeparateWithTextAndPhoto() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val photo = PendingFile.Photo("draft.png", "image/png", "")
        val files = mutableStateListOf<PendingFile>(photo)
        var running by mutableStateOf(true)
        var sent = 0
        val stop: () -> Unit = { running = false }
        compose.setContent {
            if (!mounted) return@setContent
            var editor by remember { mutableStateOf(TextFieldValue("draft")) }
            ComposerSurface(
                model, rememberCouiBackdrop(), Modifier.width(320.dp), rememberComposerInput("chat"),
                editor, { editor = it }, files, "", "",
                online = false, waiting = false, current = { true }, openModel = {}, cwd = "",
                viewport = ChatViewport(180.dp, 0.dp, 60.dp, keyboard = true),
                stopTask = if (running) stop else null, jump = {}, pendingCount = 2,
            ) { size, _, _ ->
                val action = composerAction(false, running, hasComposerInput(editor.text, files), "queue")
                ComposerSendButton(action, size, null, singleRow = true) { sent++ }
            }
        }
        compose.onNodeWithContentDescription(ComposerAction.QUEUE.label).assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("待处理 {0}", "2")).assertIsDisplayed()
        val stopButton = compose.onNodeWithContentDescription(ComposerAction.STOP.label)
        stopButton.assertIsDisplayed().performClick()
        stopButton.assertDoesNotExist()
        compose.onNodeWithContentDescription(ComposerAction.SEND.label).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertTextEquals("draft")
        compose.runOnIdle {
            assertSame(photo, files.single())
            assertEquals(0, sent)
        }
    }

    @Test fun compactSendRetainsItsFullTouchTarget() {
        var sent = false
        compose.setContent {
            if (mounted) ComposerSendButton(ComposerAction.SEND, 44.dp, null, singleRow = true) { sent = true }
        }
        compose.onNodeWithContentDescription(ComposerAction.SEND.label)
            .assertWidthIsEqualTo(44.dp).assertHeightIsEqualTo(44.dp)
            .performTouchInput { click(androidx.compose.ui.geometry.Offset(2f, center.y)) }
        compose.runOnIdle { assertTrue(sent) }
    }

    @Test fun switchingRowsKeepsFocusAndReservesSpaceForSend() {
        val compact = mutableStateOf(false)
        compose.setContent {
            if (!mounted) return@setContent
            var text by remember { mutableStateOf("") }
            Box(Modifier.width(300.dp)) {
                ComposerRows(compact.value, editor = {
                    BasicTextField(text, { text = it }, Modifier.weight(1f).testTag("editor"),
                        maxLines = if (compact.value) 1 else 6)
                }, controls = {
                    Spacer(Modifier.size(44.dp).testTag("send"))
                })
            }
        }
        val editor = compose.onNodeWithTag("editor")
        val send = compose.onNodeWithTag("send")
        editor.performClick().performTextInput("draft")
        compose.runOnIdle { compact.value = true }
        editor.assertIsFocused().performTextInput(" text")
        editor.assertTextEquals("draft text")
        send.assertWidthIsEqualTo(44.dp).assertHeightIsEqualTo(44.dp)
        val field = editor.getUnclippedBoundsInRoot()
        val button = send.getUnclippedBoundsInRoot()
        assertTrue(field.right <= button.left && field.bottom <= button.bottom)
        compose.runOnIdle { compact.value = false }
        editor.assertIsFocused().assertTextEquals("draft text")
        assertTrue(editor.getUnclippedBoundsInRoot().bottom <= send.getUnclippedBoundsInRoot().top)
    }
}
