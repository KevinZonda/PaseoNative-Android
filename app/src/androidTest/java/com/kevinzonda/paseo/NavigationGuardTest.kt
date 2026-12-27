package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NavigationGuardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun uploadingKeepsTheCurrentSessionAndDrawerOpen() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val host = Host(uuid(), "Desk", Endpoint("ws://localhost:1"), "", "")
        val model = compose.runOnIdle {
            PaseoModel(app).apply {
                tabs.attach(host.uid)
                page = Page.Chat
                agentId = "uploading"
                workspaceId = "work"
                uploading = true
                glass = 0
            }
        }
        var closed = false
        val mounted = mutableStateOf(true)
        val filter = mutableStateOf(NavigationFilter.All)
        try {
            compose.setContent {
                if (mounted.value) CompositionLocalProvider(
                    LocalMotion provides false,
                    LocalSessionFilter provides filter,
                ) {
                    NavigationPanel(model, host, drawer = true) { closed = true }
                }
            }
            val create = compose.onNodeWithContentDescription(ui("新建会话"))
            create.performClick()
            compose.runOnIdle {
                assertFalse(closed)
                assertEquals(ui("请等待发送完成"), model.error)
                model.navigate(Page.NewChat)
                assertEquals(Page.Chat, model.page)
                assertEquals("uploading", model.agentId)
                assertEquals("work", model.workspaceId)
                assertTrue(model.uploading)
                assertNull(model.tabs.draft)
                model.uploading = false
            }
            create.performClick()
            compose.runOnIdle {
                assertTrue(closed)
                assertEquals(Page.NewChat, model.page)
                assertNotNull(model.tabs.draft)
            }
        } finally {
            compose.runOnIdle { mounted.value = false }
            compose.runOnIdle {
                model.tabs.detach()
                model.storage.save("work-tabs/${host.uid}", "")
            }
        }
    }
}
