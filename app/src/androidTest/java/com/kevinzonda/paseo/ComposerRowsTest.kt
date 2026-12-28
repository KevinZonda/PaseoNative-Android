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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.ChatSurface
import com.kevinzonda.paseo.feature.chat.ChatViewport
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

    @Composable
    private fun Controls(
        action: ComposerAction, size: Dp, narrow: Boolean,
        singleRow: Boolean = false, stopping: Boolean = false, guardStop: Boolean = false,
        stop: () -> Unit = {}, send: (ComposerAction) -> Unit = {},
        beforeSend: @Composable () -> Unit = {},
    ) {
        ComposerSendControls(
            action, switchProvider = false, supportsQueue = true, supportsSteer = true,
            size = size, send = send, stopTask = stop, stopping = stopping, guardStop = guardStop,
            narrow = narrow, singleRow = singleRow, ready = { true }, unsupported = {},
            beforeSend = beforeSend,
        )
    }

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
                agentId = "chat", hasSendOptions = !waiting, uploading = uploading,
            ) { size, narrow, _ ->
                val action = composerAction(waiting, true, hasComposerInput(editor.text, files), "queue")
                Controls(action, size, narrow)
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
            compose.onNodeWithContentDescription(ComposerAction.STOP.label).assertDoesNotExist()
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
        val delivery = ComposerDelivery()
        var online = false
        compose.setContent { if (mounted) DeliveryFailure(delivery, true, ready = { online }) {} }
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
        val retry = compose.onNodeWithText(ui("重试")).assertIsDisplayed().assertHasClickAction()
        retry.performClick()
        compose.onNodeWithText(ui("重试发送？")).assertDoesNotExist()
        compose.runOnIdle { online = true }
        retry.performClick()
        compose.onNodeWithText(ui("重试发送？")).assertIsDisplayed()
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
                    viewport = viewport, agentId = "chat",
                ) { size, narrow, _ ->
                    Controls(composerAction(false, running, editor.text.isNotBlank(), "queue"), size, narrow)
                }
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

    @Test fun expandKeepsFullTargetAlignedToSendAndFirstLineAcrossWidths() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        var width by mutableStateOf(340.dp)
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalDensity provides Density(1f)) {
                ComposerSurface(
                    model, rememberCouiBackdrop(), Modifier.width(width), rememberComposerInput("chat"),
                    TextFieldValue(), {}, remember { mutableStateListOf() }, "", "",
                    online = false, waiting = false, current = { true }, openModel = {}, cwd = "",
                    viewport = ChatViewport(600.dp, 0.dp, 60.dp, keyboard = false), agentId = "chat",
                ) { size, narrow, _ -> Controls(ComposerAction.SEND, size, narrow) }
            }
        }
        val expand = compose.onNodeWithContentDescription(ui("展开输入框"))
        val collapse = compose.onNodeWithContentDescription(ui("收起输入框"))
        val hint = compose.onNodeWithText(ui("输入消息，@文件，/命令"), useUnmergedTree = true)
        val send = compose.onNodeWithContentDescription(ComposerAction.SEND.label)
        for (size in listOf(340.dp, 412.dp)) {
            compose.runOnIdle { width = size }
            val button = expand.fetchSemanticsNode().boundsInRoot
            assertEquals(44f, button.width, 0f)
            assertEquals(44f, button.height, 0f)
            val icon = compose.onNodeWithContentDescription(ui("展开输入框"), useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            assertEquals(send.fetchSemanticsNode().boundsInRoot.center.x, icon.center.x, 1f)
            assertEquals(hint.fetchSemanticsNode().boundsInRoot.center.y, icon.center.y, 2f)
            expand.performTouchInput { click() }
            collapse.assertIsDisplayed().performClick()
        }
    }

    @Test fun stopReplacesSendAfterReceiptAndIgnoresDoubleTaps() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        var mounted by mutableStateOf(true)
        var stopping by mutableStateOf(false)
        var running by mutableStateOf(false)
        var editor by mutableStateOf(TextFieldValue("draft"))
        var requests = 0
        compose.setContent {
            if (!mounted) return@setContent
            val input = rememberComposerInput("chat")
            ComposerSurface(
                model, rememberCouiBackdrop(), Modifier.width(340.dp), input,
                editor, { editor = it }, remember { mutableStateListOf() }, "", "",
                online = false, waiting = false, current = { true }, openModel = {}, cwd = "",
                viewport = ChatViewport(600.dp, 0.dp, 60.dp, keyboard = false),
                agentId = "chat",
            ) { size, narrow, _ ->
                Controls(composerAction(false, running, editor.text.isNotBlank(), "queue"), size, narrow,
                    stopping = stopping, guardStop = input.recentReceipt != null,
                    stop = { requests++; stopping = true },
                    send = { input.recentReceipt = "sent"; editor = TextFieldValue(); running = true })
            }
        }
        val stop = compose.onNodeWithContentDescription(ComposerAction.STOP.label)
        val expand = compose.onNodeWithContentDescription(ui("展开输入框"))
        val send = compose.onNodeWithContentDescription(ComposerAction.SEND.label)
        val target = send.getUnclippedBoundsInRoot()
        val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertTrue(target.top >= expand.getUnclippedBoundsInRoot().bottom)
        compose.mainClock.autoAdvance = false
        try {
            send.performClick()
            compose.mainClock.advanceTimeBy(100)
            send.assertDoesNotExist()
            stop.assertIsNotEnabled().performTouchInput { click() }
            assertEquals(target, stop.getUnclippedBoundsInRoot())
            assertEquals(field, compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot())
            compose.runOnIdle { assertEquals(0, requests) }
            compose.mainClock.advanceTimeBy(400)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        stop.assertIsEnabled()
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

    @Test fun narrowPhoneKeepsStopBesideQueueForTextOrJustAnAttachment() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val files = mutableStateListOf<PendingFile>()
        var editor by mutableStateOf(TextFieldValue("draft"))
        var sent: ComposerAction? = null
        compose.setContent {
            if (!mounted) return@setContent
            val action = composerAction(false, true, hasComposerInput(editor.text, files), "queue")
            ComposerSurface(
                model, rememberCouiBackdrop(), Modifier.width(320.dp), rememberComposerInput("chat"),
                editor, { editor = it }, files, "codex", "GPT", online = false, waiting = false,
                current = { true }, openModel = {}, cwd = "", agentId = "chat",
                viewport = ChatViewport(600.dp, 0.dp, 60.dp, keyboard = false),
                hasSendOptions = action.behavior != null,
            ) { size, narrow, _ ->
                Controls(action, size, narrow, send = { sent = it }) { ComposerMeter(null, size) {} }
            }
        }
        val queue = compose.onNodeWithContentDescription(ComposerAction.QUEUE.label)
        val stop = compose.onNodeWithContentDescription(ComposerAction.STOP.label)
        val end = queue.getUnclippedBoundsInRoot()
        val secondary = stop.getUnclippedBoundsInRoot()
        assertEquals(end.left, secondary.right)
        assertEquals(end.top, secondary.top)
        queue.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
        compose.runOnIdle {
            editor = TextFieldValue()
            files.add(PendingFile.Photo("draft.png", "image/png", ""))
        }
        stop.assertIsDisplayed()
        queue.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(ComposerAction.QUEUE, sent); files.clear() }
        queue.assertDoesNotExist()
        assertEquals(end.left, stop.getUnclippedBoundsInRoot().left)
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
                    hasSendOptions = true, jump = {}, pendingCount = 2,
                ) { size, narrow, _ ->
                    Controls(ComposerAction.QUEUE, size, narrow, singleRow = true) {
                        if (!narrow) Spacer(Modifier.size(size)) // context meter
                        Spacer(Modifier.size(size)) // dictation
                    }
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
                hasSendOptions = running, jump = {}, pendingCount = 2,
            ) { size, narrow, _ ->
                val action = composerAction(false, running, hasComposerInput(editor.text, files), "queue")
                Controls(action, size, narrow, singleRow = true, stop = stop, send = { sent++ })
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
