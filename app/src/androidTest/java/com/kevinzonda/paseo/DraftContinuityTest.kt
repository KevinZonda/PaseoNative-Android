package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.composer.ComposerAction
import com.kevinzonda.paseo.feature.files.FileDraft
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DraftContinuityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun returningToTheSameConversationReusesOnlyItsUnconfirmedMessageId() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        compose.runOnIdle {
            val model = PaseoModel(app)
            val route = Conversation(uuid(), "test", "agent")
            val delivery = model.queueDraft(route).delivery
            val original = delivery.begin(ComposerAction.SEND, "hello", emptyList(), null)
            delivery.fail(original)
            assertNull(model.queueDraft(route.copy(agent = "other")).delivery.attempt)
            val returned = model.queueDraft(route.copy()).delivery
            assertEquals(original.id, returned.begin(ComposerAction.SEND, "hello", emptyList(), null).id)
        }
    }

    @Test fun clearingOfflineHistoryKeepsWorkspaceDraftAndUnsavedFile() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val host = Host(uuid(), "Test", Endpoint("ws://127.0.0.1:1"), "", "")
        compose.runOnIdle {
            val model = PaseoModel(app)
            try {
                model.connect(host)
                model.workspaceId = "test"
                model.tabs.newDraft()
                val tab = model.tabs.draft!!
                model.tabs.editDraft(tab.id, tab.fields().put("title", "unfinished"))
                model.tabs.flush()
                val key = WorkspaceKey(host.uid, "test", "/test") to "note.txt"
                val file = FileDraft(json("content" to "example"), 0)
                file.field.edit { replace(0, 7, "unsaved") }
                model.explorer.edits[key] = file
                val snapshot = model.explorer.snapshot(key.first)

                model.clearCache()
                assertNotSame(snapshot, model.explorer.snapshot(key.first))
                assertSame(file, model.explorer.edits[key])
                assertTrue(file.dirty)
                model.tabs.detach()
                model.tabs.attach(host.uid)
                assertEquals("unfinished", model.tabs.selected("test")!!.fields().str("title"))
            } finally {
                model.disconnect(host)
                model.storage.save("work-tabs/${host.uid}", "")
            }
        }
    }
}
