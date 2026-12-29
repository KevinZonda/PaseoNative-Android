package com.kevinzonda.paseo.feature.tools

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.os.Build
import android.os.Process
import androidx.core.content.edit
import com.kevinzonda.paseo.BuildConfig
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.feature.composer.ComposerAction
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*

internal data class ExitRecord(val time: Long, val pid: Int, val reason: String, val status: Int, val rss: Long) {
    fun display() = "${logTime(time)}  pid=$pid  $reason  status=$status  rssKiB=$rss"
}

internal data class DiagnosticReport(
    val rows: List<LogRow>,
    val faults: List<Fault>,
    val exits: List<ExitRecord>?,
) {
    fun render() = buildString {
        appendLine("Paseo Native ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})  Android API ${Build.VERSION.SDK_INT}")
        appendLine("Local time zone: ${java.time.ZoneId.systemDefault()}")
        appendLine("\n[System process exits]")
        if (exits == null) appendLine("Unavailable") else exits.forEach { appendLine(it.display()) }
        appendLine("\n[Uncaught exceptions]")
        faults.forEach { appendLine(logTime(it.time)); appendLine(it.summary); appendLine(it.stack) }
        appendLine("\n[Events, oldest first]")
        rows.asReversed().forEach { appendLine(it.display()) }
    }
}

internal object Diagnostics {
    private val writer = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + writer)
    private val outstanding = AtomicInteger()
    private lateinit var app: Application
    private lateinit var journal: DiagnosticJournal
    private val prefs get() = app.getSharedPreferences("diagnostics", 0)
    @Volatile var enabled = false
        private set
    @Volatile private var recent = emptyList<LogRow>()
    private val sends = SendTimings { step, number, ms -> record(step, elapsed = ms, send = number) }

    fun beginSend(key: String, clickedAtNanos: Long, host: String, agent: String) =
        if (enabled) sends.begin(key, clickedAtNanos, host, agent) else null

    fun sendAttempt(key: String) = sends.attempt(key)
    fun sendVisible(key: String) { if (enabled) sends.visible(key) }
    fun sendEvent(host: String, payload: Json) {
        if (enabled) sends.event(host, payload)
    }

    fun install(application: Application) {
        app = application
        journal = DiagnosticJournal(File(app.noBackupFilesDir, "diagnostics"))
        enabled = prefs.getBoolean("enabled", true)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val main = Thread.currentThread()
        if (previous != null && previous !is DiagnosticCrashHandler) {
            Thread.setDefaultUncaughtExceptionHandler(DiagnosticCrashHandler(previous) { thread, error ->
                if (enabled) journal.crash(System.currentTimeMillis(), Process.myPid(),
                    BuildConfig.VERSION_NAME, thread === main, error, recent)
            })
        }
        record(LogStep.Start)
    }

    fun recording(value: Boolean) {
        enabled = value
        if (!value) sends.clear()
        prefs.edit { putBoolean("enabled", value) }
    }

    // Only a bounded in-memory tail is touched by the caller. The crash handler can
    // capture it even if the last queue transition has not reached disk.
    @Synchronized
    fun record(step: LogStep, action: ComposerAction? = null, attachments: Int? = null,
        count: Int? = null, failure: Throwable? = null, elapsed: Long? = null, send: Long? = null) {
        if (!enabled) return
        val info = listOfNotNull(
            action?.let { "mode=" + it.name }, attachments?.let { "attachments=$it" },
            count?.let { "queue=$it" }, failure?.let { "type=" + failureType(it) },
            send?.let { "send=$it" },
            elapsed?.let { "ms=$it" },
        ).joinToString(" ")
        val row = LogRow(System.currentTimeMillis(), Process.myPid(), BuildConfig.VERSION_NAME, step, info)
        recent = recent.takeLast(31) + row
        if (outstanding.get() >= 128) return
        outstanding.incrementAndGet()
        scope.launch {
            try { runCatching { journal.append(row) } } finally { outstanding.decrementAndGet() }
        }
    }

    @Suppress("UseKtx") // edit { } discards the result; report a failed commit to the UI.
    suspend fun clear() = withContext(writer) {
        sends.clear()
        synchronized(this@Diagnostics) { recent = emptyList() }
        journal.clear()
        // System-owned exit history cannot be deleted by the app.
        check(prefs.edit().putLong("cutoff", System.currentTimeMillis()).commit())
    }

    suspend fun snapshot(): DiagnosticReport = withContext(writer) {
        val cutoff = prefs.getLong("cutoff", 0)
        val exits = runCatching {
            checkNotNull(app.getSystemService(ActivityManager::class.java))
                .getHistoricalProcessExitReasons(app.packageName, 0, 32)
                .filter { it.processName == app.packageName && it.timestamp > cutoff }
                .map { ExitRecord(it.timestamp, it.pid, exitReason(it.reason), it.status, it.rss) }
        }.getOrNull()
        DiagnosticReport(journal.rows(), journal.crashes(), exits)
    }

    private fun exitReason(code: Int) = when (code) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE CRASH"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW MEMORY"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNAL"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER STOPPED"
        ApplicationExitInfo.REASON_EXIT_SELF -> "SELF EXIT"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION FAILED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE RESOURCE USAGE"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE UPDATED"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "PACKAGE CHANGED"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION CHANGED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY DIED"
        ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        else -> "OTHER ($code)"
    }
}
