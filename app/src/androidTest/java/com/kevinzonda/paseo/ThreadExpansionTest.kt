package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.lazy.LazyColumn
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
        compose.onNodeWithText(ui("其他会话")).assertDoesNotExist()
        val current = compose.onNodeWithText("Current").assertIsSelected()
        val older = compose.onNodeWithText("Older").assertIsDisplayed().assertIsNotSelected()
        val first = current.getUnclippedBoundsInRoot()
        val next = older.getUnclippedBoundsInRoot()
        assertEquals(first.left, next.left)
        assertEquals(first.bottom, next.top)
        compose.runOnIdle { assertEquals(0, closes) }
        current.performClick()
        compose.runOnIdle { assertEquals(1, closes) }
    }

    @Test fun loneTabOpensDirectlyWithoutAnExtraWorkspaceRow() {
        drawer("a", chats = 1)
        compose.onNodeWithText("Thread").assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("展开") + ui("会话")).assertDoesNotExist()
        compose.onNodeWithText("Current").assertIsSelected().performClick()
        compose.runOnIdle { assertEquals(1, closes) }
    }

    @Test fun addingASecondTabRevealsBothAndClosingItRestoresDirectEntry() {
        drawer("a", chats = 1)
        compose.onNodeWithContentDescription(ui("在此新建会话")).performClick()
        compose.onNodeWithText("Thread").assertIsDisplayed()
        compose.onNodeWithText("Current").assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("新会话草稿")).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, model.tabs.size("w"))
            model.tabs.closeDraft("w", checkNotNull(model.tabs.draft))
        }
        compose.onNodeWithText("Thread").assertDoesNotExist()
        compose.onNodeWithText("Current").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(2, closes) }
    }

    private fun projectWithTwoWorkspaces() {
        drawer("a", chats = 1)
        compose.runOnIdle {
            val owner = model.pool.getValue(host.uid)
            owner.spaces = listOf(
                json("id" to "w", "title" to "Thread", "projectDisplayName" to "Repo", "projectId" to "repo"),
                json("id" to "w2", "title" to "Second", "projectDisplayName" to "Repo", "projectId" to "repo"),
            )
            owner.agents = owner.agents + json("id" to "other", "title" to "Sibling", "workspaceId" to "w2")
        }
    }

    @Test fun longPressOnAProjectOffersAllItsWorkspacesWithoutOpeningOne() {
        projectWithTwoWorkspaces()
        compose.onNodeWithText("Repo").performTouchInput { longClick() }
        compose.onNodeWithText("Thread").assertIsDisplayed()
        compose.onNodeWithText("Second").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, closes)
            assertEquals("w", model.workspaceId)
            assertNull(model.tabs.draft)
        }
    }

    @Test fun projectPlusAsksWhereToCreateAndUsesTheChosenWorkspace() {
        projectWithTwoWorkspaces()
        compose.onNodeWithContentDescription(ui("新建会话") + " · Repo").performClick()
        compose.onNodeWithText(ui("选择工作区")).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, closes)
            assertNull(model.tabs.draft)
        }
        compose.onNodeWithText("Second").performClick()
        compose.runOnIdle {
            assertEquals("w2", model.workspaceId)
            assertEquals(1, model.tabs.size("w"))
            assertNotNull(model.tabs.draft)
            assertEquals(1, closes)
        }
    }

    @Test fun inspectingARemoteChatDoesNotSelectTheSameIdOnTheCurrentHost() {
        drawer("a", chats = 1, remote = true)
        compose.onNodeWithText("Remote project").performScrollTo().performClick()
        compose.onNodeWithText("Remote chat").performScrollTo().performTouchInput { longClick() }
        compose.onNodeWithText(ui("打开会话")).assertIsDisplayed()
        compose.runOnIdle {
            assertNull(model.active)
            assertEquals(0, closes)
        }
    }

    @Test fun singleUntabbedChatKeepsItsActionsEvenWithSavedExpansion() {
        val agent = json("id" to "a", "title" to "Review changes", "provider" to "codex")
        val section = NavigationWorkspace(json("id" to "w", "title" to "main"), listOf(agent))
        val summary = workspaceSummary(section, WorkspaceGroup())
        val events = mutableListOf<String>()
        compose.setContent {
            if (mounted.value) CompositionLocalProvider(
                LocalMotion provides false, LocalWorkspaceLayout provides WorkspaceLayout(navigation = 268),
            ) {
                LazyColumn {
                    workspaceRows(
                        section, summary, grouped = true, expanded = true, selected = false, online = true, narrow = true,
                        closing = null, toggle = { events.add("toggle") }, switch = { events.add("switch") },
                        draftActions = {}, open = { events.add("open ${it.id}") },
                        more = { events.add(it?.id ?: "workspace") }, create = { events.add("create") },
                    )
                }
            }
        }
        compose.onNodeWithText("main").assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("收起") + ui("会话")).assertDoesNotExist()
        compose.onNodeWithContentDescription("Codex").assertIsDisplayed()
        val chat = compose.onNodeWithText("Review changes")
        chat.performTouchInput { longClick() }
        compose.onNodeWithContentDescription(ui("会话操作")).assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("在此新建会话")).performClick()
        chat.performClick()
        compose.runOnIdle { assertEquals(listOf("a", "create", "open a"), events) }
    }

    @Test fun singleChatLongPressKeepsWorkspaceActionsAccessible() {
        drawer(chats = 1)
        compose.runOnIdle { model.select(model.pool.getValue(host.uid)) }
        compose.onNodeWithText("Current").performTouchInput { longClick() }
        compose.onNodeWithText(ui("打开会话")).assertIsDisplayed()
        compose.onNodeWithText(ui("工作区操作")).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, closes) }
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
