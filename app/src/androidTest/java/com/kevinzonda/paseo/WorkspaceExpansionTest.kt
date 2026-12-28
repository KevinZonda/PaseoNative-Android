package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.navigation.*
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class WorkspaceExpansionTest {
    @get:Rule val compose = createComposeRule()
    private val desk = Host(uuid(), "Desk", Endpoint("localhost", id = "server"), "", "")
    private val laptop = Host(uuid(), "Laptop", Endpoint("localhost"), "", "")
    private var mounted by mutableStateOf(true)
    private val filter = mutableStateOf(NavigationFilter.All)
    private lateinit var model: PaseoModel

    private fun fixture(vararg hosts: Host): PaseoModel {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        return PaseoModel(app).apply {
            glass = 0
            for (host in hosts) pool[host.uid] = HostSession(host).apply {
                spaces = listOf(json("id" to "w", "title" to "${host.name} thread", "projectDisplayName" to "Repo"))
                agents = listOf("a", "b").map { id ->
                    json("id" to id, "title" to "${host.name} chat $id", "workspaceId" to "w")
                }
            }
        }
    }

    @After fun dispose() {
        compose.runOnIdle { mounted = false }
        compose.runOnIdle {
            if (::model.isInitialized) for (host in listOf(desk, laptop))
                forgetNavigationHost(model, host.uid)
        }
    }

    @Test fun projectFoldPreservesChildrenAndForgettingOneHostClearsOnlyItsTree() {
        compose.runOnIdle {
            model = fixture(desk, laptop)
            model.select(model.pool.getValue(desk.uid))
            val tree = model.workspaceExpansion
            tree.toggle(desk.uid, "w")
            tree.toggle(laptop.uid, "w")
            tree.toggleParent(desk.uid, "a")
            tree.toggleParent(laptop.uid, "b")
            tree.toggleProject(desk.uid, "workspace/w")
            val restored = WorkspaceExpansion(model)
            assertTrue("workspace/w" in restored.foldedProjects(desk.uid))
            assertTrue(restored.isExpanded(desk.uid, "w"))
            assertTrue("a" in restored.expandedParents(desk.uid))
            assertFalse("a" in restored.expandedParents(laptop.uid))
            assertTrue(restored.foldedProjects(laptop.uid).isEmpty())
            forgetNavigationHost(model, desk.uid)
            assertFalse(tree.isExpanded(desk.uid, "w"))
            assertTrue(tree.expandedParents(desk.uid).isEmpty())
            assertTrue(tree.foldedProjects(desk.uid).isEmpty())
            val reloaded = WorkspaceExpansion(model)
            assertFalse(reloaded.isExpanded(desk.uid, "w"))
            assertTrue(reloaded.expandedParents(desk.uid).isEmpty())
            assertTrue("b" in reloaded.expandedParents(laptop.uid))
            assertTrue(reloaded.foldedProjects(desk.uid).isEmpty())
            assertTrue(reloaded.isExpanded(laptop.uid, "w"))
        }
    }

    @Test fun homeAndDrawerShareChangesEvenWhenThePreviousPageHasSavedState() {
        model = compose.runOnIdle { fixture(desk) }
        var drawer by mutableStateOf(false)
        compose.setContent {
            if (!mounted) return@setContent
            val pages = rememberSaveableStateHolder()
            CompositionLocalProvider(LocalMotion provides false, LocalSessionFilter provides filter) {
                pages.SaveableStateProvider(if (drawer) "chat" else "home") {
                    NavigationPanel(model, desk, drawer) {}
                }
            }
        }
        val thread = compose.onNodeWithText("Desk thread")
        val chat = compose.onNodeWithText("Desk chat b")
        chat.assertDoesNotExist()
        thread.performClick()
        chat.assertIsDisplayed()
        compose.runOnIdle { drawer = true }
        chat.assertIsDisplayed()
        thread.performClick()
        chat.assertDoesNotExist()
        compose.runOnIdle { drawer = false }
        chat.assertDoesNotExist()
        thread.assertIsDisplayed()
    }

    @Test fun onlyParentOpensDirectlyAndFiltersRevealCollapsedChildrenWithoutAddingTabs() {
        model = compose.runOnIdle {
            fixture(desk).apply {
                val owner = pool.getValue(desk.uid)
                select(owner)
                val child = owner.agents.last().apply {
                    put("labels", json("paseo.parent-agent-id" to "a", "paseo.parent-server-id" to "server"))
                    put("status", "running")
                    put("updatedAt", "2026-01-02")
                }
                owner.agents = listOf(child, owner.agents.first())
            }
        }
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false, LocalSessionFilter provides filter) {
                NavigationPanel(model, desk, drawer = true) {}
            }
        }
        val parent = compose.onNodeWithText("Desk chat a")
        val child = compose.onNodeWithText("Desk chat b")
        parent.assertIsDisplayed()
        child.assertDoesNotExist()
        compose.runOnIdle { filter.value = NavigationFilter.Active }
        child.assertIsDisplayed()
        compose.runOnIdle { filter.value = NavigationFilter.All }
        child.assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("展开子代理（{0}）", 1)).performClick()
        child.assertIsDisplayed()
        compose.runOnIdle { assertTrue(model.tabs.groupFor("w").tabs.isEmpty()) }
        child.performClick()
        compose.runOnIdle { assertTrue(model.tabs.groupFor("w").current?.id == "b") }
        compose.onNodeWithContentDescription(ui("收起子代理（{0}）", 1)).performClick()
        child.assertDoesNotExist()
        parent.assertIsSelected()
        parent.performClick()
        compose.runOnIdle { assertTrue(model.agentId == "a") }
    }

    @Test fun expandedWorkspaceSurvivesPanelDisposalAndFreshModel() {
        model = compose.runOnIdle { fixture(desk) }
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false, LocalSessionFilter provides filter) {
                NavigationPanel(model, desk, drawer = true) {}
            }
        }
        compose.onNodeWithText("Desk thread").performClick()
        val chat = compose.onNodeWithText("Desk chat b")
        chat.assertIsDisplayed()
        compose.runOnIdle { mounted = false }
        chat.assertDoesNotExist()
        compose.runOnIdle { mounted = true }
        chat.assertIsDisplayed()
        compose.runOnIdle { mounted = false }
        chat.assertDoesNotExist()
        compose.runOnIdle {
            model = fixture(desk)
            mounted = true
        }
        chat.assertIsDisplayed()
    }

    @Test fun remoteExpansionFollowsItsHostAndDoesNotExpandTheSameIdOnAnotherHost() {
        model = compose.runOnIdle { fixture(desk, laptop) }
        var primary by mutableStateOf(desk)
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false, LocalSessionFilter provides filter) {
                key(primary.uid) { NavigationPanel(model, primary, drawer = true) {} }
            }
        }
        val remoteThread = compose.onNodeWithText("Laptop thread", substring = true)
        remoteThread.performScrollTo().performClick()
        val laptopChat = compose.onNodeWithText("Laptop chat a")
        laptopChat.performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Desk thread").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Desk chat a").assertDoesNotExist()
        compose.runOnIdle { primary = laptop }
        compose.onNodeWithText("Laptop thread").assertIsDisplayed()
        laptopChat.assertIsDisplayed()
        compose.onNodeWithText("Laptop thread").performClick()
        compose.runOnIdle { primary = desk }
        remoteThread.performScrollTo().assertIsDisplayed()
        laptopChat.assertDoesNotExist()
    }
}
