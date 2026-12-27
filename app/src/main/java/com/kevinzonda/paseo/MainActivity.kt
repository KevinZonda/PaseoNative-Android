package com.kevinzonda.paseo

import android.app.*
import android.content.*
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import com.itos.coui.menu.ProvideCouiMenuBackdrop
import com.itos.coui.theme.CouiTheme
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    private val model by viewModels<PaseoModel>()

    override fun onResume() {
        super.onResume()
        model.notices.visible(true)
    }

    override fun onPause() {
        model.notices.visible(false)
        super.onPause()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        model.notices.input()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(cleanIntent(intent))
        receive(intent)
    }

    // Keep the link and its credentials out of activity state and downstream listeners.
    private fun cleanIntent(incoming: Intent) =
        if (incoming.action == Intent.ACTION_VIEW) Intent(this, MainActivity::class.java)
        else incoming

    private fun receive(incoming: Intent) {
        if (incoming.action != Intent.ACTION_VIEW) {
            model.notices.receive(incoming)
        } else if (incoming.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            model.pairing.receive(incoming.dataString.orEmpty())?.let { model.error = it }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val incoming = intent
        setIntent(cleanIntent(incoming))
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receive(incoming)
        enableEdgeToEdge()
        setContent {
            val m = model
            val dark =
                when (m.theme) {
                    1 -> false
                    2 -> true
                    else -> isSystemInDarkTheme()
                }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            val colors = paseoColors(dark, m.darkTone)
            CompositionLocalProvider(
                LocalDark provides dark,
                LocalMotion provides motionAllowed(m.motion),
                LocalGlassLevel provides m.glass,
                com.itos.coui.effect.LocalCouiContourGlowEnabled provides (m.glass == 2),
            ) {
                CouiTheme(darkTheme = dark, colorScheme = colors.scheme) {
                    CompositionLocalProvider(LocalPaseoPalette provides colors) {
                        // Record the opaque host window, never the dialog consuming its pixels.
                        ProvideCouiMenuBackdrop(isolateContent = false) { source ->
                            val window = com.itos.coui.menu.rememberCouiWindowBackdrop()
                            ProvideCouiMenuBackdrop(backdrop = window.takeIf { m.glass > 0 }) {
                                NativeApp(m, if (m.glass > 0) source else Modifier)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NativeApp(m: PaseoModel, modifier: Modifier = Modifier) {
    // Host switches recreate the page subtree. Keep cross-host restore confirmation outside it.
    var restore by remember { mutableStateOf<CommandRestoreTarget?>(null) }
    BackHandler(enabled = m.page != Page.Home) { m.back() }
    Box(modifier.fillMaxSize().background(palette.background)) {
        Box(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        ) {
            val motion = LocalMotion.current
            key(m.active?.uid) {
                WorkspaceWindow(m) {
                    AnimatedContent(
                        m.page,
                        transitionSpec = {
                            val ms = if (motion) 245 else 0
                            (fadeIn(tween(ms)) +
                                slideInHorizontally(if (motion) spring(dampingRatio = .92f, stiffness = 540f) else snap()) {
                                    if (targetState == Page.Home) -it / 10 else it / 9
                                }) togetherWith fadeOut(tween(ms / 2))
                        },
                        label = "navigation",
                    ) { screen ->
                        when (screen) {
                            Page.Home -> Home(m)
                            Page.Hosts -> Hosts(m)
                            Page.Settings -> Settings(m)
                            Page.Chat -> Chat(m)
                            Page.NewChat -> NewChat(m)
                            Page.Search -> Search(m)
                            Page.CommandCenter -> CommandCenter(m) { restore = it }
                            Page.Commands -> Commands(m)
                            Page.Files -> FilesScreen(m)
                            Page.Git -> GitScreen(m)
                            Page.Terminal -> TerminalScreen(m)
                            Page.Archive -> Archive(m)
                            Page.Schedules -> Schedules(m)
                            Page.Plugins -> Plugins(m)
                            Page.Scripts -> Scripts(m)
                            Page.Usage -> Usage(m)
                        }
                    }
                }
            }
            restore?.let { CommandRestore(m, it) { restore = null } }
            RichLinkHost(m)
            PairingLinkHost(m)
            DownloadStatus(m, Modifier.align(Alignment.BottomCenter))
            Notice(
                m,
                Modifier.align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(bottom = 10.dp),
            )
        }
    }
}
