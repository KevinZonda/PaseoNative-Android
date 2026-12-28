package com.kevinzonda.paseo.feature.chat

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.ui

internal data class ApprovalPreview(
    val title: String,
    val description: String,
    val commands: List<String>,
    val fields: List<Pair<String, String>>,
)

internal fun String.approvalExcerpt(limit: Int = 400): String {
    if (length <= limit) return this
    val end = if (this[limit - 1].isHighSurrogate()) limit - 1 else limit
    return take(end) + "…"
}

internal fun approvalPreview(request: Json): ApprovalPreview {
    val input = request.obj("input")
    val detail = request.obj("detail")
    val sources = listOf(input, detail, detail.obj("input"))
    // The provider can send a display command different from the requested input.
    // Only collapse exact matches. Preserve whitespace, quoting and argument arrays.
    val commands = sources.flatMap { listOf(it.str("command"), it.str("cmd")) }
        .filter(String::isNotBlank).distinct()
    val title = request.str("title", request.str("name", ui("需要确认")))
    val heading = commands.firstOrNull { title == it || title.endsWith(": $it") || title.endsWith("：$it") }
        ?.let { title.removeSuffix(it).trimEnd(' ', ':', '：').ifBlank { ui("需要确认") } }
        ?: title
    val description = request.str("description", input.str("description", input.str("reason")))
        .takeUnless { it == title || it in commands }.orEmpty()
    val fields = buildList<Pair<String, String>> {
        fun field(label: String, vararg keys: String) {
            for (src in sources) for (key in keys) {
                val value = src.opt(key) as? String ?: continue
                if (value.isNotBlank() && value != description && value !in commands)
                    add(label to value.approvalExcerpt())
            }
        }
        field(ui("工作目录"), "cwd", "workdir", "working_directory")
        field(ui("文件"), "filePath", "file_path", "path")
        field(ui("地址"), "url")
        field(ui("搜索"), "query", "pattern")
        if (input.rows("questions").isEmpty()) {
            field(ui("内容"), "plan", "text", "unifiedDiff", "content")
            if (isEmpty() && commands.isEmpty()) {
                // Unknown tool payloads still get a compact, labelled argument summary.
                for (src in sources) for (key in src.keys()) {
                    if (size >= 3) break
                    if (key == "type" || src.isNull(key)) continue
                    val value = src.str(key)
                    if (value.isNotBlank() && value != description)
                        add(key.approvalExcerpt(48) to value.approvalExcerpt())
                }
            }
        }
    }
    return ApprovalPreview(
        heading.approvalExcerpt(140), description.approvalExcerpt(), commands, fields.distinct().take(4),
    )
}

// The daemon expects a single answer string per header. Track actual taps separately
// so an option containing a comma never turns into two checked rows.
internal data class ApprovalAnswer(val text: String, val choices: List<String> = emptyList()) {
    fun selected(label: String, multiple: Boolean): Boolean =
        if (multiple) label in choices else label == text

    fun choose(label: String, multiple: Boolean): ApprovalAnswer {
        if (!multiple) return ApprovalAnswer(label)
        val next = if (label in choices) choices - label else choices + label
        return ApprovalAnswer(next.joinToString(", "), next)
    }

    companion object {
        fun typed(text: String, options: List<Json>): ApprovalAnswer {
            val parts = if (options.any { it.str("label") == text }) listOf(text)
                else text.split(", ").filter(String::isNotBlank).distinct()
            return ApprovalAnswer(text, parts)
        }
    }
}
