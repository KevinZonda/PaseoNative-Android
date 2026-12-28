package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.chat.Chat
import com.kevinzonda.paseo.feature.files.ExplorerTab
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.navigation.WorkspaceWindow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ComposerChangesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun workspaceUpdatesDriveThePillWithoutToolCallsAndOpenChanges() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val host = Host(uuid(), "Demo", Endpoint("localhost"), "", "")
        val session = HostSession(host)
        val model = compose.runOnIdle { PaseoModel(app) }
        val savedHost = model.prefs.getString("host", null)
        val savedOnline = model.prefs.getStringSet("online-hosts", null)
        var mounted by mutableStateOf(true)
        fun workspace(add: Int, remove: Int) = json(
            "id" to "work", "cwd" to "/repo",
            "diffStat" to json("additions" to add, "deletions" to remove),
        )
        try {
            compose.runOnIdle {
                session.spaces = listOf(workspace(0, 0))
                session.agents = listOf(json("id" to "chat", "workspaceId" to "work", "title" to "Review"))
                model.hosts = listOf(host)
                model.pool[host.uid] = session
                model.select(session)
                model.workspaceId = "work"
                model.agentId = "chat"
                model.navigate(Page.Chat)
                model.glass = 0
            }
            compose.setContent {
                if (mounted) CompositionLocalProvider(LocalMotion provides false) {
                    WorkspaceWindow(model) { Chat(model) }
                }
            }
            val pill = compose.onNodeWithContentDescription(ui("查看工作区改动"), substring = true)
            pill.assertDoesNotExist()
            compose.runOnIdle { session.spaces = listOf(workspace(19, 3)) }
            pill.assertIsDisplayed().assert(hasText("+19  -3"))
            compose.runOnIdle { session.spaces = listOf(workspace(0, 0)) }
            pill.assertDoesNotExist()
            compose.runOnIdle { session.spaces = listOf(workspace(4, 0)) }
            pill.assert(hasText("+4  -0")).performClick()
            compose.runOnIdle {
                val key = WorkspaceKey(host.uid, "work", "/repo")
                assertEquals(ExplorerTab.Changes, model.explorer.position(key).tab)
            }
            compose.onNodeWithText(ui("改动")).assertIsDisplayed()
        } finally {
            compose.runOnIdle { mounted = false }
            compose.runOnIdle {
                model.tabs.detach()
                model.storage.save("work-tabs/${host.uid}", "")
                model.prefs.edit().putString("host", savedHost).putStringSet("online-hosts", savedOnline).apply()
            }
        }
    }
}
