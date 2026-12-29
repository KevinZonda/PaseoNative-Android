package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.feature.composer.*
import com.kevinzonda.paseo.navigation.WorkspaceWindow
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

    @Test fun missingDraftAttachmentsRequireReviewBeforeSending() {
        compose.runOnIdle {
            val draft = model.tabs.draft!!
            val file = PendingFile.Document("original.txt", "text/plain", "test", byteArrayOf())
            model.tabs.editDraft(draft.id, draft.fields().recordDraftAttachments(emptyList(), listOf(file)))
        }
        val warning = compose.onNodeWithText(ui("{0} 个附件未恢复，点按查看", 1))
        warning.assertIsDisplayed().performClick()
        compose.onNodeWithText("original.txt").assertIsDisplayed()
        compose.onNodeWithText(ui("取消")).performClick()
        warning.assertIsDisplayed().performClick()
        compose.onNodeWithText(ui("忽略缺失附件")).performClick()
        warning.assertDoesNotExist()
        compose.runOnIdle {
            Assert.assertTrue(model.tabs.draft!!.fields().missingDraftAttachments(emptyList()).isEmpty())
            Assert.assertFalse(model.tabs.submitting)
        }
    }

    @Test fun attachmentOnlyDraftSurvivesCreationFailure() {
        val send = compose.onNodeWithContentDescription(ui("发送"))
        send.assertIsNotEnabled()
        val file = PendingFile.Document("example.txt", "text/plain", "test", byteArrayOf())
        val files = compose.runOnIdle { model.filesFor("draft/" + model.tabs.draft!!.id) }
        compose.runOnIdle { files.add(file) }
        send.assertIsEnabled().assertHasClickAction()
        val tray = compose.onNodeWithText(ui("{0} 个附件", 1))
        val initial = tray.assertIsDisplayed().getUnclippedBoundsInRoot()
        compose.runOnIdle {
            model.tabs.deliveries[model.tabs.draft!!.id] = DraftDelivery(null, uploading = true)
        }
        compose.onNodeWithContentDescription(ComposerAction.BUSY.label).assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText(ui("正在处理附件…")).assertDoesNotExist()
        compose.onNodeWithText(ui("正在创建会话…")).assertDoesNotExist()
        Assert.assertEquals(initial, tray.getUnclippedBoundsInRoot())
        compose.runOnIdle { model.tabs.deliveries.getValue(model.tabs.draft!!.id).phase = SendPhase.Awaiting }
        compose.onNodeWithText(file.name).assertIsDisplayed()
        compose.onNodeWithText(ui("正在创建会话…")).assertIsDisplayed()
        compose.onNodeWithText(ui("开始对话")).assertDoesNotExist()
        compose.runOnIdle { model.tabs.deliveries.clear() }
        send.assertIsEnabled().assertHasClickAction()
        compose.runOnIdle { files.clear() }
        send.assertIsNotEnabled()
    }
}
