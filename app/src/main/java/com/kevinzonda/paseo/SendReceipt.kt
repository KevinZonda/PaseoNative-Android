package com.kevinzonda.paseo

internal val sendModes = listOf("queue", "steer", "interrupt")

internal data class SendReceipt(val queued: Boolean, val disposition: String)

internal fun sendReceipt(reply: Json, agent: String, key: String): SendReceipt {
    check(reply.str("agentId") == agent && reply.opt("accepted") == true &&
        reply.str("messageId").let { it.isBlank() || it == key }) { ui("主机未接收消息") }
    return SendReceipt(reply.str("deliveryStatus") == "queued", reply.str("disposition"))
}
