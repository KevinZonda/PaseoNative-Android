package com.kevinzonda.paseo.feature.composer

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.agentUsageReports
import com.kevinzonda.paseo.core.protocol.hostUsageMode
import com.kevinzonda.paseo.core.protocol.usageEnabled
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.provider.ProviderIcon
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*

private fun Number?.valid() = this?.toDouble()?.takeIf { it.isFinite() && it >= 0 }

private fun Json.quantity(key: String) = (opt(key) as? Number).valid()

internal fun quotaUsedPct(data: Json): Double? =
    data.quantity("usedPct")
        ?: data.quantity("remainingPct")?.takeIf { it <= 100 }?.let { 100.0 - it }

internal fun quotaRemaining(data: Json): Double? {
    data.quantity("remaining")?.let {
        return it
    }
    val limit = data.quantity("limit") ?: return null
    return data.quantity("used")?.takeIf { it <= limit }?.let { limit - it }
}

private fun localTimestamp(value: String): String? = runCatching {
    Instant.parse(value)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern(ui("M 月 d 日 HH:mm"), uiLocale))
}
    .getOrNull()

internal fun resetCountdown(resetsAt: String, now: Instant): String? {
    val reset = runCatching { Instant.parse(resetsAt) }.getOrNull() ?: return null
    val seconds = java.time.Duration.between(now, reset).seconds
    if (seconds <= 0) return ui("已到重置时间")
    if (seconds < 60) return ui("不到 1 分钟后重置")
    val days = seconds / 86400
    val hours = seconds / 3600 % 24
    val minutes = seconds / 60 % 60
    return when {
        days > 0 -> ui("{0} 天", days) + (if (hours > 0) ui(" {0} 小时", hours) else "")
        hours > 0 -> ui("{0} 小时", hours) + (if (minutes > 0) ui(" {0} 分钟", minutes) else "")
        else -> ui("{0} 分钟", minutes)
    } + ui("后重置")
}

@Composable
private fun QuotaReset(resetsAt: String) {
    val stamp = localTimestamp(resetsAt) ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(Instant.now(), lifecycle, resetsAt) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val reset = Instant.parse(resetsAt)
            while (true) {
                value = Instant.now()
                val remaining = java.time.Duration.between(value, reset).seconds
                if (remaining <= 0) break
                // Only the minute, or the hour for multi-day windows, can change.
                val step = if (remaining >= 86_400) 3_600L else 60L
                delay(minOf(remaining, remaining % step + 1) * 1_000L)
            }
        }
    }
    val countdown = resetCountdown(resetsAt, now) ?: return
    Hint("$countdown  $stamp")
}

private fun amount(value: Double) =
    NumberFormat.getNumberInstance(Locale.CHINA).apply { maximumFractionDigits = 2 }.format(value)

private fun windowTitle(label: String) =
    when (label.lowercase(Locale.ROOT)) {
        "week",
        "weekly",
        "weekly limit" -> ui("每周额度")
        "day",
        "daily",
        "daily limit" -> ui("每日额度")
        "month",
        "monthly",
        "monthly limit" -> ui("每月额度")
        "5h",
        "5-hour",
        "5 hour" -> ui("5 小时额度")
        else -> label
    }

@Composable
private fun ReportWindow(window: Json) {
    val used = quotaUsedPct(window)
    val resets = localTimestamp(window.str("resetsAt"))
    if (used == null && resets == null) return
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                windowTitle(window.str("label", window.str("shortLabel", ui("额度")))),
                Modifier.weight(1f),
                fontSize = 15.sp,
            )
            if (used != null)
                Text(ui("已用 {0}%", amount(used)), fontWeight = FontWeight.Medium, fontSize = 14.sp)
        }
        if (used != null) {
            val progress by
                animateFloatAsState(
                    (used / 100).coerceIn(0.0, 1.0).toFloat(),
                    tween(if (LocalMotion.current) 280 else 0),
                    label = "quota",
                )
            val tint =
                when {
                    used >= 90 || window.str("tone") == "danger" -> palette.error
                    used >= 70 || window.str("tone") == "warning" ->
                        if (LocalDark.current) Color(0xffffb54a) else Color(0xffc67512)
                    else -> accent
                }
            UsageBar(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                color = tint,
                trackColor = muted.copy(alpha = .15f),
            )
        }
        if (resets != null) QuotaReset(window.str("resetsAt"))
    }
}

@Composable
private fun ReportBalance(balance: Json) {
    val remaining = quotaRemaining(balance)
    val used = balance.quantity("used")
    val quantity = remaining ?: used ?: return
    val formatted =
        when (balance.str("unit")) {
            "usd" -> NumberFormat.getCurrencyInstance(Locale.US).format(quantity)
            "requests" -> amount(quantity) + ui(" 次")
            "tokens" -> amount(quantity) + " tokens"
            else -> amount(quantity)
        }
    val label = balance.str("label", if (balance.str("unit") == "credits") "Credits" else ui("余额"))
    UsageLine(label, (if (remaining != null) ui("剩余 ") else ui("已用 ")) + formatted)
    QuotaReset(balance.str("resetsAt"))
}

@Composable
internal fun ProviderQuota(entry: Json, provider: String, providerLabel: String, inset: Boolean = true) {
    val current = entry.obj("report")
    val stale =
        current.str("status") != "available" &&
            entry.obj("lastSuccessful").obj("report").str("status") == "available"
    val report = if (stale) entry.obj("lastSuccessful").obj("report") else current
    val source = entry.str("sourceLabel", providerLabel)
    val label =
        listOf(source, report.str("planLabel"))
            .filter(String::isNotBlank)
            .distinct()
            .joinToString("  ")
    val timestamp =
        if (stale) entry.obj("lastSuccessful").str("fetchedAt")
        else entry.str("successfulAt", report.str("observedAt", entry.str("fetchedAt")))
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = if (inset) 17.dp else 0.dp)
            .background(palette.surfaceVariant.copy(alpha = .68f), RoundedCornerShape(20.dp))
            .padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProviderIcon(provider, size = 21.dp, tint = ink)
            Text(
                label,
                Modifier.padding(start = 8.dp),
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
            )
        }
        val account = entry.obj("account").str("label")
        if (account.isNotBlank()) Hint(account)
        if (stale || entry.has("refreshDeferred")) Hint(ui("本次刷新未完成，显示上一次可用的额度"))
        when (report.str("status")) {
            "available" -> {
                report.rows("windows").forEach { ReportWindow(it) }
                report.rows("balances").forEach { ReportBalance(it) }
                report.rows("details").forEach { UsageLine(it.str("label"), it.str("value")) }
                localTimestamp(timestamp)?.let { Hint(ui("更新于 {0}", it)) }
            }
            "not_fetched" -> Hint(ui("点按刷新获取额度"))
            "error" -> Hint(report.str("error", ui("无法读取额度")))
            else -> Hint(report.obj("problem").str("detail", ui("该账号暂不提供额度数据")))
        }
    }
}

@Composable
internal fun AgentQuota(client: Daemon, a: Json, providers: List<Json>, info: () -> Json) {
    // The agent-scoped RPC is the source of truth for account membership.
    // Never reuse reports from the host-wide Usage page (even for the same provider).
    if (a.id.isBlank() || info().hostUsageMode(agent = true) == null) return
    val provider = a.str("provider")
    val providerLabel =
        providers.find { it.str("provider") == provider }?.str("label", provider) ?: provider
    key(client, client.hostUsage.revision, a.id, a.str("usageScopeKey"), provider) {
        var reports by remember { mutableStateOf(listOf<Json>()) }
        var counter by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var failure by remember { mutableStateOf("") }
        LaunchedEffect(counter) {
            loading = true
            failure = ""
            try {
                if (!client.usageEnabled(info())) {
                    reports = emptyList()
                    failure = ui("主机已关闭用量统计")
                    return@LaunchedEffect
                }
                reports = client.agentUsageReports(a.id, force = counter > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = ui("暂时无法读取当前会话的账号额度")
            } finally {
                loading = false
            }
        }
        Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(1.dp).background(palette.outlineVariant))
        Row(
            Modifier.fillMaxWidth().padding(start = 19.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GroupTitle(ui("账号额度"), Modifier.weight(1f))
            if (loading)
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    Spinner(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            else
                LinkButton(onClick = { counter++ }) {
                    Icon(I.Refresh, null, Modifier.size(17.dp))
                    Text(ui("刷新"), Modifier.padding(start = 4.dp))
                }
        }
        if (failure.isNotEmpty())
            Hint(failure, Modifier.padding(horizontal = 19.dp, vertical = 5.dp))
        else if (reports.isEmpty() && !loading)
            Hint(ui("该会话暂无账号额度数据"), Modifier.padding(horizontal = 19.dp))
        reports.forEach { entry ->
            ProviderQuota(entry, provider, providerLabel)
            Spacer(Modifier.height(10.dp))
        }
    }
}
