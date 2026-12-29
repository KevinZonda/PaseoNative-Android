package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry

private val paragraph = "保持当前阅读位置，检查长段落、换行与中英文混排。The viewport changes while new messages arrive. "
private fun code(turn: Int, lines: Int) = buildString {
    appendLine("```kotlin")
    repeat(lines) {
        appendLine("val row${turn}_$it = entries.filter { it.visible }.map { it.text.trim() }.take($it) // 视口内消息")
    }
    appendLine("```")
}

// Stable row IDs and content across screen sizes. Default remains the original glass benchmark.
internal fun stressEntry(sample: String?, i: Int): Entry? {
    if (sample !in listOf("text", "code", "mixed")) return null
    val length = if (sample == "mixed") 6 else 2
    val turn = i / length
    val index = i % length
    val item = when {
        index == 0 -> json("type" to "user_message", "text" to "第 $turn 轮，检查布局与滚动。")
        sample == "mixed" && index in 2..4 -> {
            val agent = index == 4
            val detail = if (agent) json("type" to "sub_agent", "childSessionId" to "child-$i", "description" to "布局检查 $turn")
                else json("type" to "shell", "command" to "git status")
            json("type" to "tool_call", "callId" to "call-$i", "status" to "completed",
                "name" to if (agent) "spawn_agent" else "shell", "detail" to detail)
        }
        else -> {
            val body = when {
                sample == "text" -> "记录 $turn " + paragraph.repeat(14)
                sample == "code" -> code(turn, 32)
                index == 1 -> "### 布局检查 $turn\n\n**阅读位置**与 `LazyColumn`\n\n- 多栏布局\n- 滑动与重排\n\n" + paragraph.repeat(2)
                else -> code(turn, 8) + "\n| 指标 | 值 |\n|---|---|\n| rows | $i |\n| turn | $turn |\n\n> " + paragraph
            }
            json("type" to "assistant_message", "text" to body)
        }
    }
    return Entry("row-$i", item, "turn-$turn", i + 1L)
}
