package com.kevinzonda.paseo

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.core.storage.Storage
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.chat.Chat
import com.kevinzonda.paseo.feature.chat.StreamMessage
import com.kevinzonda.paseo.feature.chat.outboxRows
import com.kevinzonda.paseo.feature.composer.*
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.navigation.WorkspaceWindow
import com.kevinzonda.paseo.navigation.SidebarSessionIcon
import com.kevinzonda.paseo.navigation.sessionStatus
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okio.ByteString
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ImageSendTest {
    @get:Rule val compose = createComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val prefs = Storage(app).prefs
    private val savedHost = prefs.getString("host", null)
    private val savedOnline = prefs.getStringSet("online-hosts", null)
    private val host = Host(uuid(), "Test", Endpoint("ws://localhost:1"), "", "")
    private val session = HostSession(host)
    private val route = Conversation(host.uid, "work", "chat")
    private val prompt = "Review this screenshot"
    private val photo = PendingFile.Photo("draft.png", "image/png", ByteArrayOutputStream().use { out ->
        Bitmap.createBitmap(16, 9, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
        out.toByteArray().b64()
    })
    private val file = json("type" to "uploaded_file", "id" to "photo", "path" to "/repo/draft.png",
        "fileName" to photo.name, "mimeType" to photo.mime)
    private var prior = 0
    private lateinit var model: PaseoModel
    private var mounted by mutableStateOf(true)

    // The real daemon processes frames but never connects. Each request waits for the test.
    private val socket = object : WebSocket {
        val client = Daemon(host, { type, payload -> model.onEvent(session, type, payload) })
        private val requests = LinkedBlockingQueue<Json>()

        fun hasCancel() = requests.any { it.str("type") == "cancel_agent_request" }

        fun receive(type: String, payload: Json) {
            client.onMessage(this, json("type" to "session",
                "message" to json("type" to type, "payload" to payload)).toString())
        }

        fun next(type: String): Json {
            val request = requests.poll(10, TimeUnit.SECONDS) ?: error("Missing $type: ${model.error}")
            assertEquals(type, request.str("type"))
            return request
        }

        fun reply(request: Json, payload: Json) =
            receive("response", payload.put("requestId", request.getString("requestId")))

        override fun request() = Request.Builder().url(host.endpoint.url).build()
        override fun queueSize() = 0L
        override fun send(text: String): Boolean {
            val message = Json(text).obj("message")
            when (message.str("type")) {
                "agent.timeline.set_subscription.request" -> reply(message, json("subscriptionId" to "sub"))
                "fetch_agent_timeline_request" -> reply(message, json(
                    "epoch" to "test", "endCursor" to json("seq" to prior),
                    "entries" to JSONArray((1..prior).map { seq ->
                        json("seq" to seq, "item" to json("type" to "notification", "message" to "Earlier $seq"))
                    }),
                ))
                "file.upload.request", "send_agent_message_request", "agent.create.request",
                "cancel_agent_request" -> requests.add(message)
            }
            return true
        }
        override fun send(bytes: ByteString) = true
        override fun close(code: Int, reason: String?) = true
        override fun cancel() {}
    }

    @After fun dispose() {
        compose.mainClock.autoAdvance = true
        try {
            compose.runOnIdle { mounted = false }
            compose.runOnIdle {
                if (::model.isInitialized) {
                    model.clearSelection()
                    model.clearCache()
                    model.detach()
                    model.storage.save("work-tabs/${host.uid}", "")
                    model.storage.save("draft/${host.uid}/chat", "")
                }
            }
        } finally {
            socket.client.close()
            prefs.edit().putString("host", savedHost).putStringSet("online-hosts", savedOnline).apply()
        }
    }

    private fun mount(
        newChat: Boolean = false, motion: Boolean = false, inlinePhotoOnly: Boolean = false,
        withPhoto: Boolean = false, showIndicators: Boolean = false,
    ) {
        // Disable startup reconnection even if a developer has local pairings on the test device.
        prefs.edit().remove("host").remove("online-hosts").apply()
        compose.runOnIdle {
            model = PaseoModel(app)
            session.spaces = listOf(json("id" to "work", "cwd" to "/repo"))
            session.agents = listOf(json("id" to "chat", "workspaceId" to "work", "provider" to "codex"))
            session.info = json("status" to "server_info", "serverId" to host.uid,
                "features" to json("uploadedImageAttachments" to !inlinePhotoOnly))
            model.hosts = listOf(host)
            model.pool[host.uid] = session
            model.select(session)
            model.glass = 0
            model.workspaceId = route.workspace
            socket.client.onOpen(socket, Response.Builder().request(socket.request()).protocol(Protocol.HTTP_1_1)
                .code(101).message("Switching Protocols").build())
            socket.receive("status", session.info)
            session.daemon = socket.client
            if (newChat) {
                model.providers = listOf(json("provider" to "codex", "status" to "ready"))
                model.tabs.newDraft()
                val tab = checkNotNull(model.tabs.draft)
                // A wide workspace otherwise also uses the prompt as its visible tab title.
                model.tabs.editDraft(tab.id, tab.fields().put("title", "Image test").put("prompt", prompt))
                model.filesFor("draft/" + tab.id).add(photo)
            } else {
                model.agentId = route.agent
                model.navigate(Page.Chat)
                model.watch(route.agent)
                model.queueDraft(route).apply {
                    editor = TextFieldValue(if (inlinePhotoOnly) "" else prompt)
                    if (withPhoto) files.add(photo)
                }
            }
        }
        compose.waitUntil(10_000) { !model.loading }
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides motion) {
                WorkspaceWindow(model) {
                    if (model.page == Page.NewChat) NewChat(model) else Chat(model)
                    if (showIndicators) Row(Modifier.testTag("delivery-icons")) {
                        val agent = model.agentsById.getValue(route.agent)
                        val status = sessionStatus(agent)
                        SidebarSessionIcon(agent, status, online = true, showProvider = true)
                        SidebarSessionIcon(agent, status, online = true, showProvider = false)
                    }
                }
            }
        }
    }

    private fun show(newChat: Boolean = false, motion: Boolean = false, inlinePhotoOnly: Boolean = false) {
        mount(newChat, motion, inlinePhotoOnly, withPhoto = true)
        compose.onNodeWithText(ui("{0} 个附件", 1)).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(ComposerAction.SEND.label).assertIsEnabled().performClick()
        compose.onNodeWithText(ui("{0} 个附件", 1)).assertDoesNotExist()
        compose.onNodeWithText(ui(if (inlinePhotoOnly) "等待确认" else "上传中")).assertIsDisplayed()
        if (!newChat) compose.onNodeWithContentDescription(ComposerAction.STOP.label).assertIsDisplayed()
        if (!newChat) compose.runOnIdle {
            val draft = model.queueDraft(route)
            assertEquals("", draft.editor.text)
            assertTrue(draft.files.isEmpty())
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(photo.name).fetchSemanticsNodes().size == 1 &&
                compose.onAllNodesWithText(ui("正在加载图片…")).fetchSemanticsNodes().isEmpty()
        }
        if (!inlinePhotoOnly) bubble()
    }

    private fun bubble() {
        compose.onNodeWithText(prompt).assertIsDisplayed()
        compose.onNodeWithContentDescription(photo.name).assertIsDisplayed().assertWidthIsAtLeast(96.dp)
    }

    private fun finishUpload(): Json {
        socket.reply(socket.next("file.upload.request"), json("file" to file))
        val request = socket.next("send_agent_message_request")
        assertEquals(prompt, request.str("text"))
        assertEquals(file.id, request.rows("attachments").single().id)
        compose.onNodeWithText(ui("等待确认")).assertIsDisplayed()
        bubble()
        return request
    }

    private fun replyToSend(request: Json, accepted: Boolean) {
        socket.reply(request, json("agentId" to route.agent, "messageId" to request.getString("messageId"),
            "accepted" to accepted))
        compose.waitUntil(10_000) { !model.sending }
    }

    private fun receipt(request: Json, accepted: Boolean) {
        replyToSend(request, accepted)
        bubble()
    }

    private fun echo(request: Json, key: String) {
        val item = json("type" to "user_message", key to request.getString("messageId"),
            "text" to prompt, "images" to request.optJSONArray("attachments"), "author" to json("label" to "Phone"))
        compose.runOnUiThread {
            socket.receive("agent_stream", json("agentId" to route.agent, "epoch" to "test", "seq" to (prior + 1),
                "event" to json("type" to "timeline", "turnId" to "turn", "item" to item)))
        }
        compose.waitUntil(10_000) { model.entries.size == prior + 1 }
    }

    private fun sendText(): Json {
        compose.onNodeWithContentDescription(ComposerAction.SEND.label).assertIsEnabled().performClick()
        // The socket has not delivered an echo or a receipt. The only copy belongs to the transcript.
        compose.onNodeWithContentDescription(ComposerAction.STOP.label).assertIsDisplayed()
        compose.onNodeWithContentDescription(ComposerAction.BUSY.label).assertDoesNotExist()
        compose.onNodeWithText(prompt).assertIsDisplayed()
        compose.onNodeWithText(ui("上传中")).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("", model.queueDraft(route).editor.text)
            assertEquals(prior, model.entries.size)
        }
        val request = socket.next("send_agent_message_request")
        assertEquals(prompt, request.str("text"))
        assertFalse(request.has("attachments"))
        assertFalse(request.has("images"))
        return request
    }

    private fun stopBeforeReceipt() {
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithContentDescription(ComposerAction.STOP.label).assertIsEnabled().performClick()
        compose.onNodeWithContentDescription(ui("正在停止…")).assertIsNotEnabled()
        assertFalse(socket.hasCancel())
    }

    private fun agent(status: String) = json("id" to route.agent, "workspaceId" to route.workspace,
        "provider" to "codex", "status" to status)

    private fun finishStop() {
        val cancel = socket.next("cancel_agent_request")
        assertEquals(route.agent, cancel.str("agentId"))
        socket.reply(cancel, json("agent" to agent("idle")))
        compose.waitUntil(10_000) { !model.isStopping(route) && model.agent?.busy == false }
        compose.onNodeWithContentDescription(ComposerAction.EMPTY.label).assertIsNotEnabled()
        assertFalse(socket.hasCancel())
    }

    @Test fun lateReceiptDoesNotRestartTheDoubleTapGuard() {
        mount()
        val request = sendText()
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { model.upsert(agent("running")) }
        compose.mainClock.autoAdvance = false
        try {
            replyToSend(request, accepted = true)
            compose.mainClock.advanceTimeBy(100)
            compose.onNodeWithContentDescription(ComposerAction.STOP.label).assertIsEnabled().performClick()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        finishStop()
    }

    @Test fun earlyStopWaitsForRunningAfterReceipt() {
        mount()
        val request = sendText()
        stopBeforeReceipt()
        replyToSend(request, accepted = true)
        compose.onNodeWithContentDescription(ui("正在停止…")).assertIsNotEnabled()
        assertFalse(socket.hasCancel())
        compose.runOnIdle { model.upsert(agent("running")) }
        finishStop()
    }

    @Test fun stopDuringUploadWaitsForReceiptEvenWhenAlreadyRunning() {
        show()
        stopBeforeReceipt()
        val request = finishUpload()
        compose.runOnIdle { model.upsert(agent("running")) }
        compose.waitForIdle()
        assertFalse(socket.hasCancel())
        replyToSend(request, accepted = true)
        finishStop()
    }

    @Test fun textJumpsToLatestOnSendAndEarlyEchoReplacesTheBubbleBeforeReceipt() {
        prior = 60
        mount(motion = true)
        val last = "Earlier $prior"
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText(last)))
            .performTouchInput { swipeDown(startY = height * .3f, endY = height * .85f) }
        compose.waitForIdle()
        compose.onNodeWithText(last).assertIsNotDisplayed()
        val request = sendText()
        compose.mainClock.autoAdvance = false
        echo(request, "clientMessageId")
        compose.mainClock.advanceTimeBy(64)
        compose.onNodeWithText("Phone").assertIsDisplayed()
        compose.onNodeWithText(prompt).assertIsDisplayed()
        compose.mainClock.autoAdvance = true
        replyToSend(request, accepted = false)
        compose.onNodeWithText(ui("发送失败 · 点击重试")).assertDoesNotExist()
        compose.onNodeWithText(prompt).assertIsDisplayed()
    }

    @Test fun textRetryKeepsTheIdAndNewDraftWhenReceiptArrivesBeforeEcho() {
        mount()
        val request = sendText()
        stopBeforeReceipt()
        val field = compose.onNode(hasSetTextAction())
        field.performSemanticsAction(SemanticsActions.SetText) { it(AnnotatedString("Next message")) }
        replyToSend(request, accepted = false)
        field.assertTextContains("Next message")
        compose.onNodeWithContentDescription(ComposerAction.SEND.label).assertIsEnabled()
        compose.onNodeWithText(prompt).assertIsDisplayed()
        compose.onNodeWithText(ui("发送失败 · 点击重试")).assertIsDisplayed().performClick()
        compose.onNodeWithText(ui("等待确认")).assertIsDisplayed()
        val retry = socket.next("send_agent_message_request")
        compose.onNodeWithContentDescription(ComposerAction.STOP.label).assertIsDisplayed()
        assertEquals(request.getString("messageId"), retry.getString("messageId"))
        assertEquals(prompt, retry.str("text"))
        replyToSend(retry, accepted = true)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(prompt).assertIsDisplayed()
        compose.onNodeWithText(ui("发送失败 · 点击重试")).assertDoesNotExist()
        echo(retry, "messageId")
        compose.onNodeWithText("Phone").assertIsDisplayed()
        compose.onNodeWithText(prompt).assertIsDisplayed()
        field.assertTextContains("Next message")
    }

    @Test fun photoEchoAppearsBeforeReceiptAndLateRejectionCannotBringBackRetry() {
        // Fill the reverse list so a replacement or fresh arrival animation would move the text.
        prior = 40
        show(motion = true)
        val before = compose.onNodeWithText(prompt).getUnclippedBoundsInRoot()
        val sent = finishUpload()
        compose.mainClock.autoAdvance = false
        echo(sent, "clientMessageId")
        compose.mainClock.advanceTimeBy(64)
        bubble()
        compose.onNodeWithText("Phone").assertIsDisplayed()
        assertEquals(before, compose.onNodeWithText(prompt).getUnclippedBoundsInRoot())
        compose.mainClock.autoAdvance = true
        receipt(sent, accepted = false)
        compose.onNodeWithText(ui("发送失败 · 点击重试")).assertDoesNotExist()
        compose.onNodeWithText("Phone").assertIsDisplayed()
    }

    @Test fun retryReusesUploadAndIdAndReceiptKeepsTheBubbleAndNextDraftUntilEcho() {
        show()
        val field = compose.onNode(hasSetTextAction())
        // Exercise the editor without an IME animation resizing the window during the bounds checks.
        field.performSemanticsAction(SemanticsActions.SetText) { it(AnnotatedString("Next message")) }
        val sent = finishUpload()
        val before = compose.onNodeWithText(prompt).getUnclippedBoundsInRoot()
        receipt(sent, accepted = false)
        field.assertTextContains("Next message")
        compose.onNodeWithText(ui("发送失败 · 点击重试")).assertIsDisplayed().performClick()
        compose.onNodeWithText(ui("等待确认")).assertIsDisplayed()
        val retry = socket.next("send_agent_message_request")
        assertEquals(sent.getString("messageId"), retry.getString("messageId"))
        assertEquals(prompt, retry.str("text"))
        assertEquals(file.id, retry.rows("attachments").single().id)
        receipt(retry, accepted = true)
        compose.mainClock.advanceTimeBy(1_000)
        bubble()
        assertEquals(before, compose.onNodeWithText(prompt).getUnclippedBoundsInRoot())
        echo(retry, "messageId")
        compose.onNodeWithText("Phone").assertIsDisplayed()
        bubble()
        field.assertTextContains("Next message")
        assertEquals(before, compose.onNodeWithText(prompt).getUnclippedBoundsInRoot())
    }

    @Test fun firstPromptUploadFailureCanReturnThePhotoAndTextToTheEditor() {
        show(newChat = true)
        socket.reply(socket.next("file.upload.request"), json("error" to "Upload failed"))
        compose.waitUntil(10_000) { !model.tabs.submitting }
        bubble()
        compose.onNodeWithText(ui("发送失败 · 点击重试")).assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText(ui("继续编辑")).performClick()
        compose.onNode(hasSetTextAction()).assertTextContains(prompt)
        compose.onNodeWithText(ui("{0} 个附件", 1)).assertIsDisplayed()
        compose.runOnIdle {
            assertSame(photo, model.filesFor("draft/" + model.tabs.draft!!.id).single())
        }
    }

    @Test fun inlinePhotoOnlyUsesTheSameBubbleUntilQueueTakesOwnership() {
        show(inlinePhotoOnly = true)
        stopBeforeReceipt()
        val request = socket.next("send_agent_message_request")
        assertEquals("", request.str("text"))
        assertEquals(photo.data, request.rows("images").single().str("data"))
        socket.reply(request, json("agentId" to route.agent, "messageId" to request.getString("messageId"),
            "accepted" to true, "deliveryStatus" to "queued"))
        compose.waitUntil(10_000) { !model.sending }
        compose.onNodeWithContentDescription(photo.name).assertDoesNotExist()
        compose.runOnIdle {
            assertNull(model.pendingTurn)
            assertFalse(socket.hasCancel())
            assertTrue(model.queueDraft(route).outbox.pending.isEmpty())
            assertTrue(model.entries.isEmpty())
        }
    }

    @Test fun bothSidebarStylesShowDeliveryUntilAcceptance() {
        mount(showIndicators = true)
        fun indicators(text: String) = compose.onAllNodes(
            hasAnyAncestor(hasTestTag("delivery-icons")) and
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text),
            useUnmergedTree = true,
        )
        val sending = indicators(ui("正在发送"))
        val failed = indicators(ui("发送") + " · " + ui("失败"))
        val first = sendText()
        compose.mainClock.advanceTimeBy(250)
        sending.assertCountEquals(2)
        replyToSend(first, accepted = false)
        sending.assertCountEquals(0)
        failed.assertCountEquals(2)
        compose.onNodeWithText(ui("发送失败 · 点击重试")).performClick()
        compose.onNodeWithText(ui("等待确认")).assertIsDisplayed()
        failed.assertCountEquals(0)
        replyToSend(socket.next("send_agent_message_request"), accepted = true)
        sending.assertCountEquals(0)
    }

    @Test fun switchingTabsKeepsUploadsAndReceiptsOnTheirOriginalRoutes() {
        show()
        val upload = socket.next("file.upload.request")
        val other = route.copy(agent = "elsewhere")
        compose.runOnIdle {
            assertFalse(model.navigationBlocked)
            model.tabs.agent(checkNotNull(model.agent))
            model.open(agent("idle").put("id", other.agent))
            assertEquals(SendPhase.Uploading, model.deliveryPhase(route))
            assertFalse(model.uploading)
            assertFalse(model.sending)
            assertNull(model.pendingTurn)
            model.queueDraft(other).editor = TextFieldValue("Second")
        }
        compose.waitUntil(10_000) { !model.loading }
        compose.onNodeWithContentDescription(ComposerAction.SEND.label).assertIsEnabled().performClick()
        val second = socket.next("send_agent_message_request")
        assertEquals(other.agent, second.str("agentId"))
        assertEquals("Second", second.str("text"))
        socket.reply(upload, json("file" to file))
        val first = socket.next("send_agent_message_request")
        assertEquals(route.agent, first.str("agentId"))
        assertEquals(file.id, first.rows("attachments").single().id)
        assertNotEquals(first.str("messageId"), second.str("messageId"))
        socket.reply(first, json("agentId" to route.agent, "messageId" to first.str("messageId"),
            "accepted" to false))
        compose.waitUntil(10_000) { model.deliveryPhase(route) == SendPhase.Failed }
        compose.runOnIdle {
            assertEquals(other, model.currentRoute)
            assertTrue(model.sending)
            assertFalse(model.navigationBlocked)
            assertEquals(SendPhase.Awaiting, model.deliveryPhase(other))
        }
        socket.reply(second, json("agentId" to other.agent, "messageId" to second.str("messageId"),
            "accepted" to true))
        compose.waitUntil(10_000) { !model.sending }
        compose.runOnIdle {
            assertNull(model.deliveryPhase(other))
            model.tabs.switch(model.tabs.group.tabs.first { it.id == route.agent })
        }
        compose.waitUntil(10_000) { !model.loading }
        compose.onNodeWithText(ui("发送失败 · 点击重试")).assertIsDisplayed().performClick()
        compose.onNodeWithText(ui("等待确认")).assertIsDisplayed()
        val retry = socket.next("send_agent_message_request")
        assertEquals(route.agent, retry.str("agentId"))
        assertEquals(first.str("messageId"), retry.str("messageId"))
        assertEquals(file.id, retry.rows("attachments").single().id)
        receipt(retry, accepted = true)
    }

    @Test fun backgroundCreationDoesNotStealTheCurrentTab() {
        mount(newChat = true)
        compose.runOnIdle {
            val doc = json("type" to "uploaded_file", "id" to "readme", "fileName" to "Readme.txt",
                "mimeType" to "text/plain", "path" to "/repo/Readme.txt")
            model.filesFor("draft/" + model.tabs.draft!!.id).add(PendingFile.Remote(doc))
        }
        compose.onNodeWithContentDescription(ComposerAction.SEND.label).assertIsEnabled().performClick()
        val upload = socket.next("file.upload.request")
        compose.runOnIdle {
            assertFalse(model.navigationBlocked)
            model.open(model.agentsById.getValue(route.agent))
            assertTrue(model.tabs.creatingDrafts)
            assertFalse(model.tabs.submitting)
        }
        socket.reply(upload, json("file" to file))
        val request = socket.next("agent.create.request")
        socket.reply(request, json("agent" to agent("idle").put("id", "created")))
        compose.waitUntil(10_000) { !model.tabs.creatingDrafts && !model.loading }
        compose.runOnIdle {
            assertEquals(route, model.currentRoute)
            assertEquals(route.agent, model.tabs.group.current?.id)
            assertTrue(model.tabs.group.tabs.any { it.id == "created" })
            assertTrue("created" in model.agentsById)
            val message = json("clientMessageId" to request.str("clientMessageId"))
            assertTrue(model.sentDocuments.forItem(message).isEmpty())
            val created = model.queueDraft(route.copy(agent = "created"))
            assertEquals("readme", created.sentDocuments.forItem(message).single().id)
        }
    }

    @Test fun compactBubbleKeepsImageAndDocumentAndExposesRetry() {
        val doc = PendingFile.Document("report.txt", "text/plain", "test", byteArrayOf())
        compactRetry(listOf(photo, doc)) {
            bubble()
            compose.onNodeWithText(doc.name).assertIsDisplayed()
        }
    }

    @Test fun compactTextBubbleExposesRetryWithoutAnImage() {
        compactRetry(emptyList()) { compose.onNodeWithText(prompt).assertIsDisplayed() }
    }

    private fun compactRetry(files: List<PendingFile>, checkContent: () -> Unit) {
        val outbox = MessageOutbox()
        val attempt = Outgoing(ComposerAction.SEND, ComposerSubmission(prompt, files), null)
        outbox.add(LocalMessage(attempt, "codex", null, SendPhase.Failed))
        var retries = 0
        compose.runOnIdle { model = PaseoModel(app) }
        compose.setContent {
            if (mounted) {
                val row = outboxRows(emptyList(), outbox).single()
                StreamMessage(model, row, compact = true, retrySend = { retries++ })
            }
        }
        checkContent()
        compose.onNodeWithText(ui("发送失败 · 点击重试")).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun returningReceiptAndEchoDoNotScrollAReaderBackToTheBottom() {
        prior = 60
        show()
        val sent = finishUpload()
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText(prompt)))
            .performTouchInput { swipeDown(startY = height * .3f, endY = height * .85f) }
        compose.waitForIdle()
        compose.onNodeWithText(prompt).assertIsNotDisplayed()
        replyToSend(sent, accepted = true)
        echo(sent, "messageId")
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText(prompt).assertIsNotDisplayed()
    }

    @Test fun firstPromptRetriesCreationWithTheSameUploadAndBridgesIntoChat() {
        show(newChat = true)
        socket.reply(socket.next("file.upload.request"), json("file" to file))
        val first = socket.next("agent.create.request")
        socket.reply(first, json("error" to "Creation failed"))
        compose.waitUntil(10_000) { !model.tabs.submitting }
        compose.onNodeWithText(ui("发送失败 · 点击重试")).assertIsDisplayed().performClick()
        val retry = socket.next("agent.create.request")
        assertEquals(first.getString("idempotencyKey"), retry.getString("idempotencyKey"))
        assertEquals(first.getString("clientMessageId"), retry.getString("clientMessageId"))
        assertEquals(file.id, retry.rows("attachments").single().id)
        socket.reply(retry, json("agent" to session.agents.single()))
        compose.waitUntil(10_000) { model.page == Page.Chat && !model.loading }
        bubble()
        echo(retry.put("messageId", retry.getString("clientMessageId")), "clientMessageId")
        compose.onNodeWithText("Phone").assertIsDisplayed()
        bubble()
    }
}
