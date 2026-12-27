package com.kevinzonda.paseo

import androidx.compose.runtime.*

internal data class QuestionReply(
    val options: ApprovalAnswer = ApprovalAnswer(""),
    val writing: Boolean = false,
    val other: String = "",
) {
    fun pick(label: String, multiple: Boolean) = copy(
        options = options.choose(label, multiple),
        writing = multiple && writing,
    )

    fun toggleOther(multiple: Boolean) = copy(
        options = if (multiple) options else ApprovalAnswer(""),
        writing = !writing,
    )

    fun value(q: Json): String? {
        val free = q.rows("options").isEmpty()
        val custom = if (free || writing) other.trim() else ""
        val combined = listOf(options.text, custom).filter { it.isNotBlank() }.joinToString(", ")
        return combined.takeIf { it.isNotBlank() || (free && q.optBoolean("allowEmpty")) }
    }
}

// Keep drafts with the active request, outside recycled transcript rows and modal windows.
internal class QuestionDraft(val questions: List<Json>) {
    private val replies = mutableStateMapOf<Int, QuestionReply>()
    var index by mutableIntStateOf(0)
    var pending by mutableStateOf(false)
    operator fun get(i: Int) = replies[i] ?: QuestionReply()
    operator fun set(i: Int, reply: QuestionReply) { replies[i] = reply }

    val answered get() = questions.indices.count { get(it).value(questions[it]) != null }

    fun response(req: Json, action: Json?): Json? {
        val allow = action == null || action.str("behavior") == "allow"
        val updated = if (allow) {
            val answers = Json()
            questions.forEachIndexed { i, q ->
                val answer = get(i).value(q) ?: return null
                // The host reads headers for Codex async, full prompts for Claude.
                // Repeated headers must not overwrite the per-question keys.
                answers.put(q.str("header", q.str("question", q.id)), answer)
                if (q.str("question").isNotBlank()) answers.put(q.str("question"), answer)
            }
            Json(req.obj("input").toString()).put("answers", answers)
        } else null
        return json(
            "behavior" to if (allow) "allow" else "deny",
            "selectedActionId" to action?.id?.takeIf { it.isNotBlank() },
            "updatedInput" to updated,
        )
    }
}

// Never replace a command approval or a custom set of grants with a generic confirmation.
internal fun Json.formQuestions(): List<Json> {
    if (str("kind", "question") != "question") return emptyList()
    val questions = obj("input").rows("questions")
    if (questions.isEmpty() || approvalPreview(this).commands.isNotEmpty()) return emptyList()
    val actions = rows("actions")
    if (actions.isNotEmpty() && (actions.count { it.str("behavior") == "allow" } != 1 ||
            actions.count { it.str("behavior") == "deny" } != 1 || actions.size != 2 ||
            actions.any { it.str("behavior") == "allow" && it.str("variant") == "danger" }))
        return emptyList()
    return questions
}

internal val Entry.isQuestionCall: Boolean
    get() = type == "tool_call" && when (item.str("name")) {
        "request_user_input_async", "request_user_input", "AskUserQuestion" -> true
        else -> false
    }

internal data class QuestionRecord(val summary: String, val body: String, val answered: Boolean)

internal fun Entry.questionRecord(answeredAsync: Boolean = false): QuestionRecord {
    val detail = item.obj("detail")
    val text = detail.str("text")
    if (answeredAsync) return QuestionRecord(text.substringAfter('\n').lineSequence().first(), text, true)
    val metadata = item.obj("metadata")
    val answers = metadata.obj("answers")
    val prompts = metadata.rows("questions")
    val pairs = prompts.map { q ->
        val answer = if (answers.optJSONArray(q.id) != null) answers.values(q.id).joinToString(", ")
            else answers.str(q.id)
        q.str("question", q.str("header")) to if (q.optBoolean("isSecret") && answer.isNotBlank()) "••••" else answer
    }
    if (pairs.isNotEmpty() && pairs.all { it.second.isNotBlank() } && toolStatus == "completed") {
        val body = prompts.indices.joinToString("\n\n") { i ->
            val (title, answer) = pairs[i]
            val prompt = prompts[i]
            val selected = answers.values(prompt.id)
            buildString {
                append(title)
                if (!prompt.optBoolean("isSecret")) {
                    for (option in prompt.rows("options")) {
                        val label = option.str("label")
                        if (label.isNotBlank()) {
                            append(if (label == answer || label in selected) "\n✓  " else "\n☐  ")
                            append(label)
                        }
                    }
                }
                append("\n").append(ui("已回答")).append("  ").append(answer)
            }
        }
        return QuestionRecord(pairs.joinToString(ui("、")) { it.second }, body, true)
    }
    if (prompts.any { it.optBoolean("isSecret") }) {
        val safe = pairs.joinToString("\n\n") { (q, a) -> "$q\n$a" }
        return QuestionRecord(pairs.first().first, safe, false)
    }
    if (item.str("name") == "AskUserQuestion" && toolStatus == "completed" &&
        detail.str("label").isNotBlank() && text.startsWith(detail.str("label") + "\n")) {
        return QuestionRecord(text.substringAfter('\n').lineSequence().first(), text, true)
    }
    // Async tools are marked completed even before the user answers. Their plain text
    // alone cannot distinguish the options from a response.
    return QuestionRecord(text.lineSequence().first(), text, false)
}
