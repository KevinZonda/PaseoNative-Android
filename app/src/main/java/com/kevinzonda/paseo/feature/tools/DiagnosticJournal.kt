package com.kevinzonda.paseo.feature.tools

import com.kevinzonda.paseo.core.network.Relay
import com.kevinzonda.paseo.ui.Request
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Only these event codes and fixed fields can reach disk. Never pass a server payload,
// a draft, an exception message or a thread name (OkHttp threads can contain URLs).
internal enum class LogGroup { App, Network, Send }

internal enum class LogStep(val title: String, val group: LogGroup = LogGroup.App) {
    Start("应用启动"),
    Resume("进入前台"),
    Pause("离开前台"),
    TrackingRequested("请求启动任务跟踪"),
    TrackingCancelled("任务在跟踪启动前结束"),
    TrackingActive("任务跟踪已进入前台"),
    TrackingStopped("任务跟踪已停止"),
    TrackingFailed("任务跟踪启动或更新失败"),
    Direct("尝试直连", LogGroup.Network),
    Relay("尝试中继连接", LogGroup.Network),
    Connected("连接成功", LogGroup.Network),
    Lost("连接中断", LogGroup.Network),
    Failed("连接失败", LogGroup.Network),
    Prepare("准备发送", LogGroup.Send),
    SendTap("点击发送", LogGroup.Send),
    SendWritten("发送请求已发出", LogGroup.Send),
    SendVisible("消息已上屏", LogGroup.Send),
    SendReceipt("收到主机回执", LogGroup.Send),
    SendFirstReply("收到首段回复", LogGroup.Send),
    PrepareFailed("准备发送失败", LogGroup.Send),
    Request("提交消息", LogGroup.Send),
    Accepted("主机已接收", LogGroup.Send),
    Queued("消息已加入队列", LogGroup.Send),
    Steered("已追加到当前任务", LogGroup.Send),
    TurnStarted("已开始新一轮", LogGroup.Send),
    Rejected("发送未确认", LogGroup.Send),
    Applied("回执已处理", LogGroup.Send),
    ApplyFailed("回执处理失败", LogGroup.Send),
    Queue("队列更新", LogGroup.Send),
    QueueSync("队列同步完成", LogGroup.Send),
    QueueError("队列同步失败", LogGroup.Send),
    QueueVisible("显示排队提示", LogGroup.Send),
    ReceiptVisible("显示发送回执", LogGroup.Send),
}

private val clock = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
internal fun logTime(ms: Long): String = clock.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

internal data class LogRow(val time: Long, val pid: Int, val version: String, val step: LogStep, val detail: String) {
    fun line() = listOf(time, pid, version, step.name, detail).joinToString("\t")
    fun display() = "${logTime(time)}  pid=$pid  v$version  ${step.name} $detail".trimEnd()

    companion object {
        fun parse(line: String): LogRow? {
            val fields = line.split('\t', limit = 5)
            if (fields.size != 5) return null
            val step = LogStep.entries.find { it.name == fields[3] } ?: return null
            return LogRow(fields[0].toLongOrNull() ?: return null, fields[1].toIntOrNull() ?: return null,
                fields[2], step, fields[4])
        }
    }
}

internal data class Fault(val time: Long, val summary: String, val stack: String)

// Keep ordinary JVM stack syntax for R8 retrace. Deliberately avoid printStackTrace,
// Throwable.toString(), suppressed diagnostics and paths supplied by callers.
private val symbol = Regex("""[a-zA-Z0-9_.$<>-]{1,240}""")
private fun framePart(s: String?) = s?.takeIf { symbol.matches(it) } ?: "unknown"
internal fun failureType(t: Throwable) = framePart(t.javaClass.name)

internal fun faultStack(error: Throwable): String = buildString {
    var current: Throwable? = error
    val seen = ArrayList<Throwable>()
    while (current != null && seen.size < 6 && seen.none { it === current }) {
        val cause = current
        if (seen.isNotEmpty()) append("Caused by: ")
        seen.add(cause)
        appendLine(failureType(cause))
        for (frame in cause.stackTrace.take(48)) {
            val file = frame.fileName
            val source = if (file != null && (file.endsWith(".kt") || file.endsWith(".java")))
                framePart(file) else "SourceFile"
            append("    at ").append(framePart(frame.className)).append('.')
                .append(framePart(frame.methodName)).append('(').append(source)
            if (frame.lineNumber >= 0) append(':').append(frame.lineNumber)
            appendLine(")")
        }
        current = cause.cause
    }
}.take(48 * 1024)

// Event I/O is serialized by Diagnostics. The crash handler uses its own file, never
// waiting for the worker, the UI thread or a coroutine to deliver the last events.
internal class DiagnosticJournal(private val dir: File, private val segmentSize: Long = 64 * 1024L) {
    private val active = File(dir, "events")
    private val older = File(dir, "events.prev")
    private fun faults() = dir.listFiles().orEmpty().filter { it.name.endsWith(".fault") }
        .sortedByDescending { it.name }

    fun append(row: LogRow) {
        dir.mkdirs()
        if (active.length() >= segmentSize) {
            if (older.exists()) check(older.delete())
            check(active.renameTo(older))
        }
        active.appendText(row.line() + "\n")
    }

    fun rows(): List<LogRow> = listOf(older, active).filter { it.isFile }
        .flatMap { it.readLines().mapNotNull(LogRow::parse) }.takeLast(300).asReversed()

    fun crash(time: Long, pid: Int, version: String, main: Boolean, error: Throwable, recent: List<LogRow>) {
        dir.mkdirs()
        val file = File(dir, "$time-$pid.fault")
        val text = buildString {
            appendLine(failureType(error))
            appendLine("Paseo $version  pid=$pid  thread=" + if (main) "main" else "worker")
            appendLine(faultStack(error))
            appendLine("Recent events")
            recent.takeLast(32).forEach { appendLine(it.display()) }
        }
        FileOutputStream(file).use { output ->
            output.write(text.toByteArray())
            output.fd.sync()
        }
        faults().drop(6).forEach { it.delete() }
    }

    fun crashes(): List<Fault> = faults().take(6).mapNotNull {
        val time = it.name.substringBefore('-').toLongOrNull() ?: return@mapNotNull null
        val text = it.readText()
        Fault(time, text.substringBefore('\n'), text.substringAfter('\n'))
    }

    fun clear() {
        (faults() + listOf(active, older)).forEach { if (it.exists()) check(it.delete()) }
    }
}

internal class DiagnosticCrashHandler(
    private val previous: Thread.UncaughtExceptionHandler,
    private val capture: (Thread, Throwable) -> Unit,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, error: Throwable) {
        try {
            runCatching { capture(thread, error) }
        } finally {
            previous.uncaughtException(thread, error)
        }
    }
}
