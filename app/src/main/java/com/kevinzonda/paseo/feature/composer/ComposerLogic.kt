package com.kevinzonda.paseo.feature.composer

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import kotlin.math.roundToInt

// The context window tracks the provider's previous turn. Billed input/output
// tokens are independent counters and cannot be used to reconstruct it.
internal data class ComposerUsage(val used: Long, val capacity: Long) {
    val fraction
        get() = (used.toDouble() / capacity).coerceIn(0.0, 1.0).toFloat()

    val percent
        get() = (used.toDouble() * 100 / capacity).roundToInt()
}

internal fun Json.tokenCount(name: String): Long? {
    val n = (opt(name) as? Number)?.toDouble() ?: return null
    return n.takeIf {
            it.isFinite() && it >= 0 && it < Long.MAX_VALUE.toDouble() && it % 1.0 == 0.0
        }
        ?.toLong()
}

internal fun composerUsage(lastUsage: Json): ComposerUsage? {
    val max = lastUsage.tokenCount("contextWindowMaxTokens")?.takeIf { it > 0 } ?: return null
    val used = lastUsage.tokenCount("contextWindowUsedTokens") ?: return null
    return ComposerUsage(used, max)
}

internal enum class ComposerAction(private val source: String, val behavior: String? = null) {
    BUSY("正在处理"),
    QUEUE("加入队列", "queue"),
    STEER("追加到当前任务", "steer"),
    INTERRUPT("中断并发送", "interrupt"),
    SEND("发送"),
    STOP("停止"),
    EMPTY("发送");

    val label get() = ui(source)
}

internal fun hasComposerInput(text: String, files: List<PendingFile>) =
    text.isNotBlank() || files.isNotEmpty()

internal fun composerAction(
    waiting: Boolean,
    running: Boolean,
    input: Boolean,
    behavior: String,
    switchProvider: Boolean = false,
    restored: Boolean = false,
) =
    when {
        waiting -> ComposerAction.BUSY
        running && !input -> ComposerAction.STOP
        !input -> ComposerAction.EMPTY
        !running -> ComposerAction.SEND
        switchProvider || restored -> ComposerAction.QUEUE
        behavior == "steer" -> ComposerAction.STEER
        behavior == "interrupt" -> ComposerAction.INTERRUPT
        else -> ComposerAction.QUEUE
    }

internal enum class SendInteraction { Send, Choose, ConfirmInterrupt, Unsupported, None }

// A queue-only host mismatch must never turn into a steer or an interrupt automatically.
internal fun ComposerAction.interaction(supportsQueue: Boolean, switchProvider: Boolean) =
    when {
        this == ComposerAction.EMPTY || this == ComposerAction.BUSY || this == ComposerAction.STOP -> SendInteraction.None
        switchProvider && behavior != null && this != ComposerAction.QUEUE -> SendInteraction.None
        this == ComposerAction.QUEUE && !supportsQueue ->
            if (switchProvider) SendInteraction.Unsupported else SendInteraction.Choose
        this == ComposerAction.INTERRUPT -> SendInteraction.ConfirmInterrupt
        else -> SendInteraction.Send
    }

internal data class ComposerToken(
    val start: Int,
    val end: Int,
    val command: Boolean,
    val query: String,
) {
    fun replace(text: String, choice: String): Pair<String, Int> {
        val suffix = text.substring(end)
        val addSpace = suffix.firstOrNull()?.isWhitespace() != true
        val insertion = choice + if (addSpace) " " else ""
        return text.substring(0, start) + insertion + suffix to (start + insertion.length)
    }
}

// Replace just the active word. A cursor in the middle of a draft must leave
// the following words and line breaks untouched.
internal fun composerToken(text: String, caret: Int): ComposerToken? {
    if (caret !in 1..text.length) return null
    var start = caret
    fun boundary(ch: Char) = ch.isWhitespace() || ch in "，。；：（）【】"
    while (start > 0 && !boundary(text[start - 1])) {
        if (caret - start >= 180) return null
        start--
    }
    if (start == caret) return null
    val command = text[start] == '/' && text.take(start).isBlank()
    if (!command && text[start] != '@') return null
    var end = caret
    while (end < text.length && !boundary(text[end])) end++
    return ComposerToken(start, end, command, text.substring(start + 1, caret))
}

internal fun findComposerModel(models: List<Json>, id: String) =
    models.firstOrNull { it.id == id } ?: models.firstOrNull { id in it.values("aliases") }
