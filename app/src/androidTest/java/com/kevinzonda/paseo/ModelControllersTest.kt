package com.kevinzonda.paseo

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.core.storage.Conversation
import org.junit.Assert.*
import org.junit.Test

class ModelControllersTest {
    private fun withModel(test: (PaseoModel) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as Application
        instrumentation.runOnMainSync {
            val store = ViewModelStore()
            try {
                val provider = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))
                test(provider[PaseoModel::class.java])
            } finally {
                store.clear()
            }
        }
    }

    @Test fun bothDisplayPagesAreAvailableOfflineAndReturnToSettings() = withModel { model ->
        model.navigate(Page.Settings)
        for (page in listOf(Page.Appearance, Page.TabletLayout)) {
            model.navigate(page)
            assertEquals(page, model.page)
            model.back()
            assertEquals(Page.Settings, model.page)
        }
        model.back()
        assertEquals(Page.Home, model.page)
    }

    @Test fun outgoingChatKeepsSelectionUntilBothPanesAreGone() = withModel { model ->
        model.agentId = "agent"
        model.navigate(Page.Chat)
        model.mountChat()
        model.mountChat()
        model.back()
        assertEquals(Page.Home, model.page)
        model.unmountChat()
        assertEquals("agent", model.agentId)
        model.unmountChat()
        assertTrue(model.agentId.isEmpty())
        assertTrue(model.entries.isEmpty())
        assertFalse(model.loading)
    }

    @Test fun navigationKeepsDraftOwnershipAndSeparatesTheSameAgentOnTwoHosts() = withModel { model ->
        val first = Conversation(uuid(), "space", "agent")
        val second = Conversation(uuid(), "space", "agent")
        val draft = model.queueDraft(first)
        draft.preferQueue = true
        model.navigate(Page.Chat)
        model.navigate(Page.Settings)
        model.back()
        assertEquals(Page.Chat, model.page)
        assertSame(draft, model.queueDraft(first))
        assertFalse(model.queueDraft(second).preferQueue)
        model.home()
        assertTrue(model.queueDraft(first).preferQueue)
    }
}
