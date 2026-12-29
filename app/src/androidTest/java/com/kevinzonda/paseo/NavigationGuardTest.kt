package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.feature.chat.ChildDirectory
import com.kevinzonda.paseo.feature.composer.PendingFile
import com.kevinzonda.paseo.navigation.DraftActions
import com.kevinzonda.paseo.navigation.LocalSessionFilter
import com.kevinzonda.paseo.navigation.NavigationFilter
import com.kevinzonda.paseo.navigation.NavigationHeading
import com.kevinzonda.paseo.navigation.NavigationPanel
import com.kevinzonda.paseo.navigation.NavigationWorkspace
import com.kevinzonda.paseo.navigation.workspaceRows
import com.kevinzonda.paseo.navigation.workspaceSummary
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.TabBook
import com.kevinzonda.paseo.feature.workspace.WorkspaceGroup
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NavigationGuardTest {
    @get:Rule val compose = createComposeRule()
    private val mounted = mutableStateOf(true)

    @After fun disposeControls() {
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
    }

    @Test fun reselectingDraftOrTerminalKeepsPreviousTab() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        compose.runOnIdle {
            val model = PaseoModel(app)
            val host = uuid()
            model.tabs.attach(host)
            try {
                model.workspaceId = "work"
                val tabs = model.tabs
                tabs.newDraft()
                val first = tabs.draft!!.id
                tabs.newDraft()
                assertEquals(first, tabs.draft!!.id)
                tabs.editDraft(first, tabs.draft!!.fields().put("prompt", "keep"))
                tabs.newDraft()
                tabs.switch(tabs.draft!!)
                assertTrue(tabs.canReturnToTab)
                tabs.back()
                assertEquals(first, tabs.draft!!.id)
                tabs.terminal(json("id" to "term", "workspaceId" to "work"))
                tabs.switch(tabs.group.current!!)
                assertTrue(tabs.canReturnToTab)
                tabs.back()
                assertEquals(first, tabs.draft!!.id)
            } finally {
                model.tabs.detach()
                model.storage.save("work-tabs/$host", "")
            }
        }
    }

    @Test fun draftActionsStayInTheirWorkspaceAndProtectFilesAndForks() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        compose.runOnIdle {
            val model = PaseoModel(app)
            val host = uuid()
            val tabs = model.tabs
            tabs.attach(host)
            try {
                model.workspaceId = "other"
                tabs.newDraft()
                val attached = tabs.draft!!
                model.filesFor("draft/${attached.id}").add(PendingFile.Photo("a.jpg", "image/jpeg", "data"))
                tabs.newDraft()
                val empty = tabs.draft!!
                assertNotEquals(attached, empty)
                model.forkContext = json("source" to "agent")
                tabs.newDraft()
                val fork = tabs.draft!!
                assertNotEquals(empty, fork)
                tabs.newDraft()
                assertEquals(empty, tabs.draft)
                model.home()
                model.workspaceId = "active"
                tabs.newDraft()
                val active = tabs.draft!!
                model.uploading = true
                tabs.clearEmptyDrafts("other")
                assertEquals(3, tabs.size("other"))
                model.uploading = false
                tabs.renameDraft("other", fork.key, "Keep")
                assertEquals(empty, tabs.selected("other"))
                tabs.closeDraft("other", attached)
                tabs.clearEmptyDrafts("other")
                assertEquals(listOf(attached.key, fork.key), tabs.groupFor("other").tabs.map { it.key })
                assertEquals("Keep", tabs.selected("other")!!.fields().str("title"))
                assertEquals(active, tabs.draft)
                assertEquals(Page.NewChat, model.page)
                tabs.detach()
                tabs.attach(host)
                assertEquals("Keep", tabs.selected("other")!!.title)
                assertEquals(active, tabs.draft)
            } finally {
                tabs.detach()
                model.storage.save("work-tabs/$host", "")
            }
        }
    }

    @Test fun sidebarLongPressManagesDraftsWithoutSwitching() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val host = uuid()
        val section = NavigationWorkspace(json("id" to "w", "title" to "Workspace"), emptyList())
        val saved = WorkspaceTab(TabKind.Draft, "saved", draft = json("prompt" to "My text").toString())
        val book = TabBook().enter("w", saved).enter("w", WorkspaceTab(TabKind.Draft, "a"))
            .enter("w", WorkspaceTab(TabKind.Draft, "b"))
        val model = compose.runOnIdle {
            PaseoModel(app).apply {
                storage.save("work-tabs/$host", book.encode())
                tabs.attach(host)
                tabs.resume("w")
            }
        }
        val target = mutableStateOf("")
        try {
            compose.setContent {
                if (mounted.value) {
                    val summary = workspaceSummary(section, model.tabs.group)
                    LazyColumn(Modifier.width(300.dp)) {
                        workspaceRows(
                            section, summary, grouped = false, expanded = true, selected = true, online = false,
                            closing = null, toggle = {}, switch = { model.tabs.switch(it) },
                            draftActions = { target.value = it.key }, open = {}, more = {}, create = {},
                        )
                    }
                    if (target.value.isNotEmpty()) DraftActions(model, "w", target.value, { target.value = "" }, {})
                }
            }
            compose.onNodeWithText("My text").performTouchInput { longClick() }
            compose.runOnIdle { assertEquals("b", model.tabs.draft!!.id) }
            compose.onNodeWithText(ui("清理空白草稿")).performClick()
            compose.runOnIdle {
                assertEquals(listOf(saved), model.tabs.group.tabs)
                assertEquals(saved, model.tabs.draft)
            }
            compose.onNodeWithContentDescription(ui("草稿操作")).assertDoesNotExist()
            compose.onNodeWithText("My text").performTouchInput { longClick() }
            compose.onNodeWithText(ui("重命名")).performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Notes")
            compose.onNodeWithText(ui("确定")).performClick()
            compose.onNodeWithText("Notes").performTouchInput { longClick() }
            compose.onNodeWithText(ui("关闭草稿")).performClick()
            compose.onNodeWithText(ui("取消")).performClick()
            compose.runOnIdle { assertEquals("My text", model.tabs.draft!!.fields().str("prompt")) }
            compose.onNodeWithText("Notes").performTouchInput { longClick() }
            compose.onNodeWithText(ui("关闭草稿")).performClick()
            compose.onNodeWithText(ui("丢弃并关闭")).performClick()
            compose.runOnIdle {
                assertEquals(0, model.tabs.size("w"))
                assertEquals(Page.Home, model.page)
            }
        } finally {
            compose.runOnIdle {
                mounted.value = false
                model.tabs.detach()
                model.storage.save("work-tabs/$host", "")
            }
        }
    }

    @Test fun sidebarLongPressTargetsTheRowAndKeepsAddButtonsAligned() {
        val events = mutableListOf<String>()
        val section = NavigationWorkspace(
            json("id" to "w", "title" to "Workspace"),
            listOf("a", "b", "closed").map { json("id" to it, "title" to it) },
        )
        val tabs = WorkspaceGroup().select(WorkspaceTab(TabKind.Agent, "a")).select(WorkspaceTab(TabKind.Agent, "b"))
        val summary = workspaceSummary(section, tabs)
        compose.setContent {
            if (mounted.value) LazyColumn(Modifier.width(300.dp)) {
                item {
                    NavigationHeading(Modifier.fillParentMaxWidth(), 0, {}, true, { events.add("project") }, {},
                        toggle = { events.add("fold") }) {
                        Text("Project", Modifier.weight(1f))
                    }
                }
                workspaceRows(
                    section, summary, grouped = true, expanded = true, selected = true, online = false,
                    closing = null, toggle = { events.add("toggle") }, switch = { events.add("switch") },
                    draftActions = {}, open = { events.add("open") }, more = { events.add(it?.id ?: "workspace") },
                    create = {},
                )
            }
        }
        fun centers(label: String) = compose.onAllNodesWithContentDescription(ui(label))
            .fetchSemanticsNodes().map { it.boundsInRoot.center.x }
        val add = centers("在此新建会话")
        assertEquals(2, add.size)
        assertEquals(add.first(), add.last(), 1f)
        assertTrue(centers("会话操作").isEmpty())
        assertTrue(centers("工作区操作").isEmpty())
        for (label in listOf("Project", "Workspace", "a", "b", "closed")) {
            compose.onNodeWithText(label).performTouchInput { longClick() }
        }
        compose.onNodeWithContentDescription(ui("{0}，{1} 个标签", ui("收起"), 2))
            .performTouchInput { longClick() }
        compose.onNodeWithText("Project").performClick()
        compose.runOnIdle {
            assertEquals(listOf("project", "workspace", "a", "b", "closed", "workspace", "fold"), events)
        }
    }

    @Test fun narrowHeadingLeavesRoomForLargeTextAndAllActions() {
        val label = "Workspace with a long name"
        var created = false
        compose.setContent {
            if (mounted.value) CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                NavigationHeading(Modifier.width(254.dp), 3, {}, true, {}, { created = true }) {
                    Text(label, Modifier.weight(1f), maxLines = 2)
                }
            }
        }
        compose.onNodeWithText(label).assertWidthIsAtLeast(220.dp)
        compose.onNodeWithContentDescription(ui("在此新建会话")).performClick()
        compose.runOnIdle { assertTrue(created) }
    }

    @Test fun managedChildCannotInterruptAnUploadOrSubmission() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle {
            PaseoModel(app).apply {
                navigate(Page.Chat)
                agentId = "parent"
                uploading = true
            }
        }
        val parent = json("id" to "parent")
        val child = json("id" to "child", "title" to "Managed child")
        compose.setContent { if (mounted.value) ChildDirectory(model, parent, emptyList(), listOf(child)) }
        val row = compose.onNodeWithText("Managed child")
        row.performClick()
        compose.runOnIdle {
            assertEquals(ui("请等待发送完成"), model.error)
            assertEquals("parent", model.agentId)
            assertTrue(model.uploading)
            model.error = ""
            model.uploading = false
            model.tabs.submitting = true
        }
        row.performClick()
        compose.runOnIdle {
            assertEquals(ui("请等待发送完成"), model.error)
            assertEquals("parent", model.agentId)
            assertTrue(model.tabs.submitting)
        }
    }

    @Test fun uploadingKeepsTheCurrentSessionAndDrawerOpen() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val host = Host(uuid(), "Desk", Endpoint("ws://localhost:1"), "", "")
        val model = compose.runOnIdle {
            PaseoModel(app).apply {
                tabs.attach(host.uid)
                navigate(Page.Chat)
                agentId = "uploading"
                workspaceId = "work"
                uploading = true
                glass = 0
            }
        }
        var closed = false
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
