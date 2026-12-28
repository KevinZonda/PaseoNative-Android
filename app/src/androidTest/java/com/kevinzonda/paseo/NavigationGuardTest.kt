package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.feature.chat.ChildDirectory
import com.kevinzonda.paseo.navigation.LocalSessionFilter
import com.kevinzonda.paseo.navigation.NavigationFilter
import com.kevinzonda.paseo.navigation.NavigationHeading
import com.kevinzonda.paseo.navigation.NavigationPanel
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
