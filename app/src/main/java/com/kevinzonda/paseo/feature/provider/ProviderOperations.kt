package com.kevinzonda.paseo.feature.provider

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.hostAllows
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui

internal class ProviderAccess(info: Json) {
    private val features = info.obj("features")
    private val read = info.hostAllows("daemon.read")
    val refresh = read || info.hostAllows("hub.execute")
    val usage = read && features.optBoolean("providerUsageList")
    val inspect = read && features.optBoolean("providerInstallation")
    val observe = inspect && features.optBoolean("ownedSubscriptions")
    val manage = observe && info.hostAllows("daemon.manage")
}

internal fun Json.requiredProviderSecret(): Json? =
    visibleProviderFields(rows("fields"), obj("values")).firstOrNull {
        it.str("type") == "secret" && it.optBoolean("required") && !obj("secretStatus").optBoolean(it.str("key"))
    }

internal suspend fun Daemon.refreshProviderSnapshot(cwd: String? = null) {
    val result = rpc("refresh_providers_snapshot_request", json("cwd" to cwd?.takeIf { it.isNotBlank() }), 90000)
    check(result.optBoolean("acknowledged")) { ui("主机未确认刷新提供方") }
}

internal fun Json.providerAmounts(): String {
    val unit = when (str("unit")) {
        "usd" -> " USD"
        "credits" -> ui(" 积分")
        "requests" -> ui(" 次请求")
        "tokens" -> " tokens"
        else -> "%"
    }
    val suffix = if (has("unit")) "" else "Pct"
    fun amount(key: String) = (opt(key + suffix) as? Number)?.let { "$it$unit" }
    return listOfNotNull(
        amount("used")?.let { ui("已用 {0}", it) },
        amount("remaining")?.let { ui("剩余 {0}", it) },
        amount("limit")?.let { ui("上限 {0}", it) },
        str("resetsAt").takeIf { it.isNotEmpty() }?.let { ui("重置时间 {0}", it) },
    ).joinToString(ui("，"))
}
