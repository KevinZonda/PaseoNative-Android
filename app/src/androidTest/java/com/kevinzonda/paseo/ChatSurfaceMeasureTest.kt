package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.chat.ChatSurface
import com.kevinzonda.paseo.navigation.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ChatSurfaceMeasureTest {
    @get:Rule val compose = createComposeRule()

    @Test fun paneAndEditorResizeShareTheFirstFrameAndKeepTheEditorMounted() {
        var height by mutableStateOf(540.dp)
        var editor by mutableStateOf(120.dp)
        var limit by mutableStateOf(320.dp)
        val frames = mutableListOf<Pair<Int, Int>>()
        var mounts = 0
        var width = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalComposerWidth provides limit) {
                Box(Modifier.requiredSize(420.dp, height).consumeWindowInsets(WindowInsets.ime)) {
                    ChatSurface(composer = { _, modifier ->
                        DisposableEffect(Unit) {
                            mounts++
                            onDispose {}
                        }
                        Spacer(modifier.fillMaxWidth().height(editor).onGloballyPositioned { width = it.size.width })
                    }) { viewport, inset ->
                        Spacer(Modifier.fillMaxSize().drawBehind {
                            frames.add(viewport.height.roundToPx() to inset.roundToPx())
                        })
                    }
                }
            }
        }
        compose.runOnIdle {
            assertEquals(listOf(540 to 120), frames.distinct())
            assertEquals(320, width)
            frames.clear()
            height = 420.dp
            editor = 76.dp
            limit = 500.dp
        }
        compose.runOnIdle {
            assertEquals(listOf(420 to 76), frames.distinct())
            assertEquals(420, width)
            assertEquals(1, mounts)
        }
    }

    @Test fun titleYieldsToTabletTabsOnlyWhenTheRemainingWidthFits() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        var count by mutableIntStateOf(1)
        var width by mutableStateOf(560.dp)
        var scale by mutableFloatStateOf(1f)
        var mounted by mutableStateOf(true)
        compose.setContent {
            if (mounted) CompositionLocalProvider(
                LocalDensity provides Density(1f, scale),
                LocalMotion provides false,
                LocalWorkspaceLayout provides WorkspaceLayout(navigation = 268),
            ) {
                Box(Modifier.requiredWidth(width)) {
                    ChatIsland(
                        model, null, rememberCouiBackdrop(), { 0f }, {}, {}, count, {},
                        draftTitle = "Draft title",
                    ) { Spacer(Modifier.size(48.dp)) }
                }
            }
        }
        val title = compose.onNodeWithText("Draft title")
        title.assertExists()
        compose.runOnIdle { count = 2 }
        title.assertDoesNotExist()
        compose.runOnIdle { width = 380.dp }
        title.assertExists()
        compose.runOnIdle {
            width = 560.dp
            scale = 1.5f
        }
        title.assertExists()
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }
}
