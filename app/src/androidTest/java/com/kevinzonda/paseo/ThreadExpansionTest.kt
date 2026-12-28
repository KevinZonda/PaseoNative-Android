package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.workspace.*
import com.kevinzonda.paseo.navigation.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class ThreadExpansionTest {
    @get:Rule val compose = createComposeRule()
    private val mounted = mutableStateOf(true)
    private val host = Host(uuid(), "Desk", Endpoint("localhost"), "", "")
    private var closes = 0
    private lateinit var model: PaseoModel

    private fun drawer(vararg open: String, chats: Int = 2, remote: Boolean = false) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        model = compose.runOnIdle {
            PaseoModel(app).apply {
                glass = 0
                pool[host.uid] = HostSession(host).apply {
                    spaces = listOf(json("id" to "w", "title" to "Thread", "projectDisplayName" to "Repo"))
                    agents = buildList {
                        if (chats > 0) add(json("id" to "a", "title" to "Current", "updatedAt" to "2026-01-02", "workspaceId" to "w"))
                        if (chats > 1) add(json("id" to "b", "title" to "Older", "updatedAt" to "2026-01-01", "workspaceId" to "w"))
                    }
                }
                if (remote) {
                    val other = Host(uuid(), "Other", Endpoint("localhost"), "", "")
                    pool[other.uid] = HostSession(other).apply {
                        spaces = listOf(json("id" to "w", "title" to "Remote project"))
                        if (chats > 0) agents = listOf(json("id" to "a", "title" to "Remote chat", "workspaceId" to "w"))
                    }
                }
                val book = open.fold(TabBook()) { book, id -> book.enter("w", WorkspaceTab(TabKind.Agent, id)) }
                storage.save("work-tabs/${host.uid}", book.encode())
                tabs.attach(host.uid)
                workspaceId = "w"
                if (chats > 0) agentId = "a"
            }
        }
        val filter = mutableStateOf(NavigationFilter.All)
        compose.setContent {
            if (mounted.value) CompositionLocalProvider(LocalMotion provides false, LocalSessionFilter provides filter) {
                NavigationPanel(model, host, drawer = true) { closes++ }
            }
        }
    }

    @After fun dispose() {
        compose.runOnIdle { mounted.value = false }
        compose.runOnIdle {
            if (::model.isInitialized) {
                model.tabs.detach()
                model.storage.save("work-tabs/${host.uid}", "")
            }
        }
    }

    @Test fun parentAndChevronOnlyToggleWhileChildStillClosesDrawer() {
        drawer("b", "a")
        val thread = compose.onNodeWithText("Thread")
        thread.performTouchInput { click() }
        compose.onNodeWithText("Older").assertIsDisplayed()
        thread.performClick()
        compose.onNodeWithText("Older").assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("{0}，{1} 个标签", ui("展开"), 2)).performClick()
        compose.runOnIdle {
            assertEquals(0, closes)
            assertEquals("a", model.tabs.selected("w")?.id)
        }
        compose.onNodeWithText("Older").performClick()
        compose.runOnIdle { assertEquals(1, closes) }
    }

    @Test fun singleTabRemainsReachableWithHistory() {
        drawer("a")
        checkCurrentAndHistory()
    }

    @Test fun mostRecentUntabbedChatRemainsReachableWithHistory() {
        drawer()
        checkCurrentAndHistory()
    }

    private fun checkCurrentAndHistory() {
        compose.onNodeWithText("Thread").performClick()
        compose.onNodeWithText("Older").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, closes) }
        compose.onNodeWithText("Current").performClick()
        compose.runOnIdle { assertEquals(1, closes) }
    }

    @Test fun loneChatOnlyOpensFromChild() {
        drawer("a", chats = 1)
        val thread = compose.onNodeWithText("Thread")
        val child = compose.onNodeWithText("Current")
        child.assertDoesNotExist()
        thread.performClick()
        child.assertIsDisplayed()
        thread.performClick()
        child.assertDoesNotExist()
        thread.performClick()
        compose.runOnIdle { assertEquals(0, closes) }
        child.performClick()
        compose.runOnIdle { assertEquals(1, closes) }
    }

    @Test fun emptyThreadOnlyCreatesDraftOnExplicitNewChat() {
        drawer(chats = 0)
        val thread = compose.onNodeWithText("Thread")
        val create = compose.onNodeWithText(ui("新建会话"))
        create.assertDoesNotExist()
        thread.performClick()
        create.assertIsDisplayed()
        thread.performClick()
        create.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, closes)
            assertNull(model.tabs.draft)
        }
        thread.performClick()
        create.performClick()
        compose.runOnIdle {
            assertEquals(1, closes)
            assertEquals(Page.NewChat, model.page)
            assertEquals("w", model.workspaceId)
            assertNotNull(model.tabs.draft)
        }
    }

    @Test fun plusBypassesExpansion() {
        drawer(chats = 0)
        compose.onNodeWithContentDescription(ui("在此新建会话")).performClick()
        compose.runOnIdle {
            assertEquals(1, closes)
            assertEquals(Page.NewChat, model.page)
            assertNotNull(model.tabs.draft)
        }
    }

    @Test fun emptyRemoteThreadDoesNotActivateHostOrCreateDraftWhenToggled() {
        drawer(chats = 0, remote = true)
        val thread = compose.onNodeWithText("Remote project")
        thread.performScrollTo().performClick()
        val create = compose.onNodeWithText(ui("新建会话"))
        create.performScrollTo().assertIsDisplayed()
        thread.performClick()
        create.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, closes)
            assertNull(model.active)
            assertNull(model.tabs.draft)
        }
    }

    @Test fun expandingRemoteWorkspaceDoesNotSwitchHostOrCloseDrawer() {
        drawer(remote = true)
        compose.onNodeWithText("Remote project").performScrollTo().performClick()
        compose.onNodeWithText("Remote chat").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Remote project").performClick()
        compose.onNodeWithText("Remote chat").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, closes)
            assertEquals(null, model.active)
        }
    }
}
