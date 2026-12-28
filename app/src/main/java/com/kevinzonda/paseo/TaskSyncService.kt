package com.kevinzonda.paseo

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.kevinzonda.paseo.feature.tools.Diagnostics
import com.kevinzonda.paseo.feature.tools.LogStep

internal const val SYNC_CHANNEL = "progress"
private const val SYNC_ID = 105
private const val STOP_ACTION = "stop-progress"

internal const val TRACKING_GRACE_MS = 60_000L
internal data class TaskProgress(
    val tasks: List<String>,
    val reconnecting: Boolean,
    val waitingHosts: List<String> = emptyList(),
)

// Only active user-requested task transfers share the existing authenticated socket. There
// is no boot receiver, wake lock, extra session or sticky service after dismissal.
class TaskSyncService : Service() {
    private val timer = Handler(Looper.getMainLooper())
    private val started = System.currentTimeMillis()
    private val timeout = Runnable { disable() }
    private var previous: TaskProgress? = null

    internal companion object {
        private var instance: TaskSyncService? = null
        private var progress: TaskProgress? = null
        private var starting = false
        private var onStopSync: (() -> Unit)? = null

        // All entry points run on the main thread. A first start requires a resumed activity.
        fun update(app: Application, next: TaskProgress?, visible: Boolean, onStop: () -> Unit) {
            if (next == null) {
                onStopSync = null
                progress = null
                if (starting) Diagnostics.record(LogStep.TrackingCancelled)
                instance?.shutdown()
                return
            }
            val live = instance
            if (live == null && progress == null && (!visible || next.reconnecting)) return
            progress = next
            onStopSync = onStop
            if (live != null) live.render(next)
            else if (!starting) {
                // New starts only come from a visible activity. A task can end before
                // onStartCommand. startForegroundService would still require promotion
                // even in that case, and Android crashes the process on early stopSelf().
                try {
                    starting = true
                    checkNotNull(app.startService(Intent(app, TaskSyncService::class.java)))
                    Diagnostics.record(LogStep.TrackingRequested)
                } catch (e: RuntimeException) {
                    Diagnostics.record(LogStep.TrackingFailed, failure = e)
                    starting = false
                    progress = null
                    onStopSync = null
                    onStop()
                }
            }
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        starting = false
        instance = this
        val current = progress
        when {
            current == null -> shutdown()
            intent?.action == STOP_ACTION -> disable()
            else -> render(current)
        }
        return START_NOT_STICKY
    }

    private fun render(current: TaskProgress) {
        if (current == previous) return
        timer.removeCallbacks(timeout)
        if (current.reconnecting) timer.postDelayed(timeout, TRACKING_GRACE_MS)
        try {
            val note = build(current)
            if (previous == null) {
                startForeground(SYNC_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                Diagnostics.record(LogStep.TrackingActive)
            } else getSystemService(NotificationManager::class.java).notify(SYNC_ID, note)
            previous = current
        } catch (e: RuntimeException) {
            Diagnostics.record(LogStep.TrackingFailed, failure = e)
            disable()
        }
    }

    private fun build(current: TaskProgress): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0,
            Intent(this, TaskSyncService::class.java).setAction(STOP_ACTION),
            PendingIntent.FLAG_IMMUTABLE)
        val title = if (current.reconnecting) ui("正在重新连接主机") else ui("{0} 个任务运行中", current.tasks.size)
        val detail = buildList {
            current.waitingHosts.take(3).forEach { add("$it  " + ui("正在重连")) }
            if (current.reconnecting && isEmpty()) add(ui("连接中断，正在恢复进度同步"))
            addAll(current.tasks.take(5 - size))
        }.joinToString("\n")
        val builder = Notification.Builder(this, SYNC_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle(title)
            .setContentText(detail.substringBefore('\n'))
            .setStyle(Notification.BigTextStyle().bigText(detail))
            .setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setWhen(started).setUsesChronometer(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, ui("停止跟踪"), stop)
                .setAuthenticationRequired(true).build())
        // Promotion is requested only during explicit ongoing monitoring, never for chat alerts.
        if (Build.VERSION.SDK_INT >= 36 && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1 &&
            !current.reconnecting &&
            getSystemService(NotificationManager::class.java).canPostPromotedNotifications()) {
            builder.setRequestPromotedOngoing(true)
        }
        return builder.build()
    }

    private fun shutdown() {
        if (instance === this) instance = null
        timer.removeCallbacks(timeout)
        if (previous != null) {
            previous = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            Diagnostics.record(LogStep.TrackingStopped)
        }
        stopSelf()
    }

    private fun disable() {
        if (instance !== this) return
        val stopped = onStopSync
        onStopSync = null
        progress = null
        shutdown()
        stopped?.invoke()
    }

    override fun onTaskRemoved(rootIntent: Intent?) = disable()
    override fun onTimeout(startId: Int, fgsType: Int) = disable()

    override fun onDestroy() {
        timer.removeCallbacks(timeout)
        if (instance === this) {
            instance = null
            progress = null
            val stopped = onStopSync
            onStopSync = null
            stopped?.invoke()
        }
        super.onDestroy()
    }
}
