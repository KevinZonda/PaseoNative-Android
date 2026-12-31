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
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.Chat
import com.kevinzonda.paseo.feature.chat.Search
import com.kevinzonda.paseo.feature.composer.NewChat
import com.kevinzonda.paseo.feature.files.DownloadStatus
import com.kevinzonda.paseo.feature.files.FilesScreen
import com.kevinzonda.paseo.feature.git.GitScreen
import com.kevinzonda.paseo.feature.host.PairingLinkHost
import com.kevinzonda.paseo.feature.media.ImageViewerHost
import com.kevinzonda.paseo.feature.media.RichLinkHost
import com.kevinzonda.paseo.feature.terminal.TerminalScreen
import com.kevinzonda.paseo.feature.tools.*
import com.kevinzonda.paseo.navigation.*
import com.kevinzonda.paseo.ui.Notice
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    private val model by viewModels<PaseoModel>()

    override fun onStart() {
        super.onStart()
        model.onForeground()
    }

    // A paused activity may still be visible in split screen or under a dialog.
    override fun onStop() {
        model.onBackground()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        Diagnostics.record(LogStep.Resume)
        model.notices.visible(true)
    }

    override fun onPause() {
        model.notices.visible(false)
        Diagnostics.record(LogStep.Pause)
        super.onPause()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        model.tabletLaunch.cancel()
        model.notices.input()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(cleanIntent(intent))
        model.tabletLaunch.cancel()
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
            model.tabletLaunch.cancel()
            model.pairing.receive(incoming.dataString.orEmpty())?.let { model.error = it }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val incoming = intent
        setIntent(cleanIntent(incoming))
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receive(incoming)
        enableEdgeToEdge()
        setContent { PaseoContent(model) }
    }
}

@Composable
internal fun ComponentActivity.PaseoContent(m: PaseoModel, modifier: Modifier = Modifier) {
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
        LocalActivityClock provides rememberActivityClock(m.activityFrameRate),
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
                        NativeApp(m, if (m.glass > 0) modifier.then(source) else modifier)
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
    Box(modifier.fillMaxSize().background(palette.background)) {
        WorkspaceWindow(m) {
            RestoreTabletLaunch(m)
            val motion = LocalMotion.current
            key(m.active?.uid) {
                PageNavigation(m, motion) { screen ->
                    when (screen) {
                        Page.Home -> Home(m)
                        Page.Hosts -> Hosts(m)
                        Page.Settings -> Settings(m)
                        Page.Appearance -> AppearanceSettings(m)
                        Page.TabletLayout -> TabletLayoutSettings(m)
                        Page.About -> AboutScreen(m)
                        Page.Licenses -> LicenseScreen(m)
                        Page.Document -> DocumentScreen(m, m.document)
                        Page.Diagnostics -> DiagnosticsScreen(m)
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
            restore?.let { CommandRestore(m, it) { restore = null } }
            RichLinkHost(m)
            ImageViewerHost(m)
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
