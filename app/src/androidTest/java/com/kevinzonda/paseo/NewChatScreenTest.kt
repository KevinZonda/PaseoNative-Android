package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*

class NewChatScreenTest {
    @get:Rule val compose = createComposeRule()
    private val uid = uuid()
    private lateinit var model: PaseoModel
    private var mounted by mutableStateOf(true)

    @Before fun show() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        model = compose.runOnIdle {
            PaseoModel(app).apply {
                tabs.attach(uid)
                tabs.newDraft()
            }
        }
        compose.setContent {
            if (mounted) WorkspaceWindow(model) { NewChat(model) }
        }
    }

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.runOnIdle {
            model.tabs.detach()
            model.storage.save("work-tabs/$uid", "")
        }
    }

    @Test fun attachmentOnlyDraftSurvivesCreationFailure() {
        val send = compose.onNodeWithContentDescription(ui("发送"))
        send.assertIsNotEnabled()
        val file = PendingFile.Document("example.txt", "text/plain", "test", byteArrayOf())
        val files = compose.runOnIdle { model.filesFor("draft/" + model.tabs.draft!!.id) }
        compose.runOnIdle { files.add(file) }
        send.assertIsEnabled().assertHasClickAction()
        compose.runOnIdle { model.tabs.submitting = true }
        compose.onNodeWithText(file.name).assertIsDisplayed()
        compose.onNodeWithText(ui("正在创建会话…")).assertIsDisplayed()
        compose.onNodeWithText(ui("开始对话")).assertDoesNotExist()
        compose.runOnIdle { model.tabs.submitting = false }
        send.assertIsEnabled().assertHasClickAction()
        compose.runOnIdle { files.clear() }
        send.assertIsNotEnabled()
    }
}
