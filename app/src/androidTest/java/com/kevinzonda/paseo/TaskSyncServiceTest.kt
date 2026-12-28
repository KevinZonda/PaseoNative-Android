package com.kevinzonda.paseo

import android.app.ActivityManager
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class TaskSyncServiceTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val disabled = AtomicBoolean(false)
    private val busy = TaskProgress(listOf("test"), false)

    @Before fun setup() {
        compose.setContent {}
        app.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(SYNC_CHANNEL, "Progress", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun update(progress: TaskProgress?, visible: Boolean = true) =
        TaskSyncService.update(app, progress, visible) { disabled.set(true) }

    // Android still exposes the calling application's own services.
    @Suppress("DEPRECATION")
    private fun service() =
        app.getSystemService(ActivityManager::class.java).getRunningServices(100)
            .firstOrNull { it.service.className == TaskSyncService::class.java.name }

    @After fun stop() {
        compose.runOnIdle { update(null) }
        compose.waitUntil(5000) { service() == null }
    }

    @Test fun finishesBeforeStartCommand() {
        // The task can complete before Android dispatches onStartCommand on the main thread.
        compose.runOnIdle {
            update(busy)
            check(service() != null)
            update(null)
        }
        compose.waitUntil(5000) { service() == null }
        assertFalse(disabled.get())
    }

    @Test fun restartAndReconnectKeepOneForegroundService() {
        compose.runOnIdle {
            update(busy, visible = false)
            check(service() == null)
            update(busy.copy(reconnecting = true))
            check(service() == null)
            repeat(10) {
                update(busy)
                update(null)
            }
            update(busy)
        }
        compose.waitUntil(5000) { service()?.foreground == true }
        compose.runOnIdle {
            update(busy.copy(reconnecting = true), visible = false)
            update(busy, visible = false)
            update(null)
            update(busy)
        }
        compose.waitUntil(5000) { service()?.foreground == true }
        assertFalse(disabled.get())
    }
}
