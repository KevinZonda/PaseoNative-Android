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
import androidx.compose.material.icons.outlined.*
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
import com.itos.coui.theme.CouiTheme
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    private val model by viewModels<PaseoModel>()

    private fun follow(intent: Intent) {
        model.handleNotification(intent.getStringExtra("host"), intent.getStringExtra("agent"))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) follow(intent)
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
            ) {
                CouiTheme(darkTheme = dark, colorScheme = colors.scheme) {
                    CompositionLocalProvider(LocalPaseoPalette provides colors) { NativeApp(m) }
                }
            }
        }
    }
}

fun showNotification(app: Application, host: String, id: String, title: String, body: String) {
    val manager = app.getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return
    val channel = "attention"
    manager.createNotificationChannel(
        NotificationChannel(channel, "会话提醒", NotificationManager.IMPORTANCE_DEFAULT)
    )
    val launch =
        Intent(app, MainActivity::class.java)
            .putExtra("host", host)
            .putExtra("agent", id)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val tap =
        PendingIntent.getActivity(
            app,
            id.hashCode(),
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    manager.notify(
        id.hashCode(),
        Notification.Builder(app, channel)
            .setSmallIcon(R.drawable.logo)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build(),
    )
}

@Composable
fun NativeApp(m: PaseoModel) {
    BackHandler(enabled = m.page != Page.Home) { m.back() }
    Box(Modifier.fillMaxSize().background(palette.background)) {
        Box(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        ) {
            val motion = LocalMotion.current
            AnimatedContent(
                m.page,
                transitionSpec = {
                    val ms = if (motion) 215 else 0
                    (fadeIn(tween(ms)) +
                        slideInHorizontally(tween(ms)) {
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
            RichLinkHost(m)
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
