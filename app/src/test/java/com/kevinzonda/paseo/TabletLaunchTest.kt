package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.workspace.TabBook
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceGroup
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.navigation.LaunchTab
import com.kevinzonda.paseo.navigation.TabletLaunch
import com.kevinzonda.paseo.navigation.foregroundAgent
import com.kevinzonda.paseo.navigation.launchTab
import org.junit.Assert.*
import org.junit.Test

class TabletLaunchTest {
    private val chat = WorkspaceTab(TabKind.Agent, "chat")
    private val draft = WorkspaceTab(TabKind.Draft, "draft", draft = json("prompt" to "unfinished").toString())

    @Test fun onlyRoutesOnceAfterDirectoryIsReady() {
        val launch = TabletLaunch()
        assertFalse(launch.claim(true, Page.Home, false))
        assertTrue(launch.claim(true, Page.Home, true))
        assertFalse(launch.claim(true, Page.Home, true))
    }

    @Test fun phoneManualNavigationAndIntentsKeepTheirDestination() {
        val phone = TabletLaunch()
        assertFalse(phone.claim(false, Page.Home, false))
        assertFalse(phone.claim(true, Page.Home, true))
        for (page in listOf(Page.Chat, Page.NewChat, Page.Settings, Page.Hosts)) {
            val launch = TabletLaunch()
            assertFalse(launch.claim(true, page, false))
            assertFalse(launch.claim(true, Page.Home, true))
        }
        val intent = TabletLaunch()
        intent.cancel()
        assertFalse(intent.claim(true, Page.Home, true))
    }

    @Test fun firstManualPairingCanOpenTheComposerButBackDoesNotRelaunchIt() {
        val launch = TabletLaunch()
        launch.cancel()
        launch.firstPairing()
        assertTrue(launch.claim(true, Page.Home, true))
        assertFalse(launch.claim(true, Page.Home, true))
    }

    @Test fun remembersTheSelectedWorkspaceEvenWhenSwitchingBackToAnExistingTab() {
        val book = TabBook().enter("first", chat).enter("second", draft)
        val restored = TabBook.decode(book.encode())
        assertEquals(LaunchTab("second", draft), restored.launchTab())
        val switched = TabBook.decode(restored.enter("first", chat).encode())
        assertEquals(LaunchTab("first", chat), switched.launchTab())
        assertEquals("unfinished", switched["second"].current!!.fields().str("prompt"))
    }

    @Test fun legacyBooksDoNotGuessBetweenProjects() {
        val older = TabBook().enter("first", chat).enter("second", draft).copy(lastWorkspace = null)
        assertNull(TabBook.decode(older.encode()).launchTab())
        val only = older.put("first", WorkspaceGroup())
        assertEquals(LaunchTab("second", draft), TabBook.decode(only.encode()).launchTab())
        assertNull(TabBook().launchTab())
    }

    @Test fun missingArchivedMovedAndBackgroundSessionsCannotBeRestored() {
        val saved = LaunchTab("work", chat)
        fun agent() = json("id" to "chat", "workspaceId" to "work")
        assertNull(saved.foregroundAgent(emptyList()))
        assertNull(saved.foregroundAgent(listOf(agent().put("archivedAt", "yesterday"))))
        assertNull(saved.foregroundAgent(listOf(agent().put("workspaceId", "elsewhere"))))
        assertNull(saved.foregroundAgent(listOf(agent().put("background", true))))
        val live = agent()
        assertSame(live, saved.foregroundAgent(listOf(live)))
    }
}
