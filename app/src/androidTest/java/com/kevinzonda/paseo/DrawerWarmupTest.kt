package com.kevinzonda.paseo

import android.content.ComponentCallbacks
import android.content.ComponentCallbacks2
import android.content.ContextWrapper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.design.LocalActivityPaused
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.navigation.LocalPageActive
import com.kevinzonda.paseo.navigation.NavigationFilter
import com.kevinzonda.paseo.navigation.rememberHostProjects
import com.kevinzonda.paseo.ui.LocalDrawerWarmup
import com.kevinzonda.paseo.ui.PanelSide
import com.kevinzonda.paseo.ui.SidePanel
import com.kevinzonda.paseo.ui.SidePanelState
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DrawerWarmupTest {
    @get:Rule val compose = createComposeRule()

    @Test fun preparedChatReusesItsViewportAfterTimeoutAndRewarmsAfterTrimAndResume() {
        val drawer = SidePanelState(PanelSide.Chat).apply { drag(begin(), PanelSide.Sessions, 1f) }
        var active by mutableStateOf(true)
        var mounts = 0
        var disposals = 0
        var listener: ComponentCallbacks2? = null
        val prepared = AtomicBoolean()
        val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getApplicationContext() = this
            override fun registerComponentCallbacks(callback: ComponentCallbacks) {
                listener = callback as ComponentCallbacks2
            }
            override fun unregisterComponentCallbacks(callback: ComponentCallbacks) {
                if (callback === listener) listener = null
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalPageActive provides active, LocalContext provides context) {
                SidePanel(
                    drawerState = drawer, filesContent = {}, prepareSessions = { prepared.set(true) },
                    drawerContent = {
                        DisposableEffect(Unit) {
                            mounts++
                            onDispose { disposals++ }
                        }
                        Box(Modifier.fillMaxSize().testTag("sessions"))
                    },
                ) {}
            }
        }
        fun show(value: Float) = compose.runOnIdle { drawer.drag(drawer.begin(), PanelSide.Sessions, value) }
        show(0f)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(12_500)
        compose.onNodeWithTag("sessions").assertDoesNotExist()
        show(1f)
        compose.onNodeWithTag("sessions").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, mounts)
            assertFalse(prepared.get())
        }
        show(0f)
        compose.runOnIdle { checkNotNull(listener).onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) }
        compose.runOnIdle {
            assertEquals(1, disposals)
            active = false
        }
        compose.runOnIdle {
            assertNull(listener)
            active = true
        }
        compose.waitUntil(5_000) { prepared.get() }
        compose.onNodeWithTag("sessions").assertDoesNotExist()
    }

    @Test fun parkedDirectoryCoalescesHostChangesUntilReveal() {
        val owner = HostSession(Host("host", "Demo", Endpoint("localhost"), "", ""))
        var parked by mutableStateOf(true)
        var size = -1
        compose.setContent {
            CompositionLocalProvider(LocalActivityPaused provides parked) {
                val directory = rememberHostProjects(owner, "", NavigationFilter.All, false)
                SideEffect { size = directory.projects.size }
            }
        }
        compose.runOnIdle {
            assertEquals(0, size)
            owner.spaces = listOf(json("id" to "project", "title" to "Project"))
        }
        compose.runOnIdle {
            assertEquals(0, size)
            parked = false
        }
        compose.runOnIdle {
            assertEquals(1, size)
            owner.spaces = emptyList()
        }
        compose.runOnIdle { assertEquals(0, size) }
    }

    @Test fun idlePreparationMeasuresWithoutDisplayingAndReusesOnFirstDrag() {
        val drawer = SidePanelState(PanelSide.Chat)
        val measured = AtomicBoolean()
        var chatDrawn = false
        var preparedAfterDraw = false
        var chatTaps = 0
        var mounts = 0
        var placed = false
        var drawn = false
        var paused = false
        var active = true
        compose.setContent {
            SidePanel(
                drawerState = drawer, filesContent = {},
                prepareSessions = { preparedAfterDraw = chatDrawn },
                drawerContent = {
                    val inactive = LocalActivityPaused.current
                    val enabled = LocalPageActive.current
                    SideEffect {
                        paused = inactive
                        active = enabled
                    }
                    DisposableEffect(Unit) {
                        mounts++
                        onDispose {}
                    }
                    Box(Modifier.fillMaxSize().testTag("sessions").layout { child, constraints ->
                        val pane = child.measure(constraints)
                        measured.set(true)
                        layout(pane.width, pane.height) { pane.place(0, 0) }
                    }.onPlaced { placed = true }.drawBehind { drawn = true })
                },
            ) {
                Box(Modifier.fillMaxSize().testTag("chat")
                    .drawBehind { chatDrawn = true }.clickable { chatTaps++ })
            }
        }
        compose.waitUntil(5_000) { measured.get() }
        compose.onNodeWithTag("sessions").assertDoesNotExist()
        compose.onNodeWithTag("chat").performTouchInput { click(center) }
        compose.runOnIdle {
            assertTrue(preparedAfterDraw)
            assertEquals(1, chatTaps)
            assertTrue(paused)
            assertFalse(active)
            assertFalse(placed)
            assertFalse(drawn)
            drawer.drag(drawer.begin(), PanelSide.Sessions, .75f)
        }
        compose.onNodeWithTag("sessions").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, mounts)
            assertFalse(paused)
            assertTrue(active)
            assertTrue(placed)
            assertTrue(drawn)
        }
    }

    @Test fun lazyViewportPreparesInSlicesBeforeTheFirstSwipe() {
        val drawer = SidePanelState(PanelSide.Chat)
        val heights = java.util.concurrent.ConcurrentSkipListSet<Int>()
        val done = AtomicBoolean()
        var mounts = 0
        compose.setContent {
            SidePanel(
                drawerState = drawer, filesContent = {}, prepareSessions = {},
                drawerContent = {
                    val warmup = LocalDrawerWarmup.current
                    if (warmup?.ready == true) SideEffect { done.set(true) }
                    if (warmup == null || warmup.list) {
                        LazyColumn(Modifier.fillMaxSize().then(warmup?.viewport ?: Modifier)
                            .layout { child, bounds ->
                                heights.add(bounds.maxHeight)
                                val rows = child.measure(bounds)
                                layout(rows.width, rows.height) { rows.place(0, 0) }
                            }) {
                            items(40) { index ->
                                if (index == 0) DisposableEffect(Unit) {
                                    mounts++
                                    onDispose { }
                                }
                                Box(Modifier.fillMaxWidth().height(48.dp).testTag("row$index"))
                            }
                        }
                    }
                },
            ) {}
        }
        compose.waitUntil(10_000) { done.get() }
        compose.runOnIdle {
            assertTrue("Expected successive viewport measurements: $heights", heights.size >= 3)
            assertEquals(1, mounts)
            drawer.drag(drawer.begin(), PanelSide.Sessions, 1f)
        }
        compose.onNodeWithTag("row0").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, mounts) }
    }

    @Test fun firstDragCancelsPendingPreparationAndImmediatelyRevealsTheDrawer() {
        val drawer = SidePanelState(PanelSide.Chat)
        val started = AtomicBoolean()
        var cancelled = false
        compose.setContent {
            SidePanel(
                drawerState = drawer, filesContent = {},
                prepareSessions = {
                    started.set(true)
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                },
                drawerContent = { Box(Modifier.fillMaxSize().testTag("sessions")) },
            ) {}
        }
        compose.waitUntil(5_000) { started.get() }
        compose.runOnIdle { drawer.drag(drawer.begin(), PanelSide.Sessions, .5f) }
        compose.onNodeWithTag("sessions").assertIsDisplayed()
        compose.runOnIdle { assertTrue(cancelled) }
    }
}
