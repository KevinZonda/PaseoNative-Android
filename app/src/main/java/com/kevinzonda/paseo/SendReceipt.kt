package com.kevinzonda.paseo

internal val sendModes = listOf("queue", "steer", "interrupt")

internal data class SendReceipt(val queued: Boolean, val disposition: String) {
    val label get() = when {
        queued -> ui("消息已加入队列")
        disposition == "steered" -> ui("已追加到当前任务")
        disposition == "turn_started" -> ui("已开始新一轮")
        else -> ui("主机已接收")
    }

    // Keep the transport result intact for diagnostics. Only an explicit queue or steering
    // request needs a confirmation of where it landed, unless the host actually queued it.
    fun showsNotice(choice: ComposerAction) =
        queued || choice == ComposerAction.STEER || choice == ComposerAction.QUEUE

    fun notice(choice: ComposerAction, observedDisposition: String = ""): String? =
        when {
            !showsNotice(choice) -> null
            !queued && choice == ComposerAction.STEER && disposition.isBlank() && observedDisposition.isNotBlank() ->
                copy(disposition = observedDisposition).label
            else -> label
        }
}

internal fun sendReceipt(reply: Json, agent: String, key: String): SendReceipt {
    check(reply.str("agentId") == agent && reply.opt("accepted") == true &&
        reply.str("messageId").let { it.isBlank() || it == key }) { ui("主机未接收消息") }
    return SendReceipt(reply.str("deliveryStatus") == "queued", reply.str("disposition"))
}

// A direct submission can be acknowledged without a disposition. Only the matching
// user message on the canonical timeline tells us which turn received it.
internal fun List<Entry>.observedDisposition(key: String, originalTurn: String): String {
    if (originalTurn.isBlank()) return ""
    val row = lastOrNull {
        it.type == "user_message" &&
            it.item.str("clientMessageId").ifEmpty { it.item.str("messageId") } == key
    } ?: return ""
    return when {
        row.turn.isBlank() -> ""
        row.turn == originalTurn -> "steered"
        else -> "turn_started"
    }
}
