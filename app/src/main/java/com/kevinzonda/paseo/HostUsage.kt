package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class HostUsageMode { Reports, Providers }

internal fun Json.hostUsageMode(agent: Boolean = false): HostUsageMode? {
    if (!hostAllows("daemon.read")) return null
    val features = obj("features")
    return when {
        features.optBoolean("usageSources") -> HostUsageMode.Reports
        // Old hosts return every account and cannot select the current agent.
        !agent && features.optBoolean("providerUsageList") -> HostUsageMode.Providers
        else -> null
    }
}

internal fun Json.legacyUsageReports() = rows("providers").mapNotNull { provider ->
    val id = provider.str("providerId").ifBlank { return@mapNotNull null }
    val report = if (provider.str("status") == "unavailable") json(
        "status" to "unavailable", "problem" to json("detail" to provider.str("error")),
    ) else provider
    json(
        "id" to id,
        "sourceId" to id,
        "sourceLabel" to provider.str("displayName", id),
        "fetchedAt" to provider.str("fetchedAt", str("fetchedAt")),
        "report" to report,
    )
}

internal suspend fun Daemon.usageEnabled(info: Json) =
    !info.obj("features").optBoolean("usageSetting") ||
        readHostSettings().obj("usage").optBoolean("enabled", true)

/** One short-lived snapshot per socket. A host response is never an agent's quota. */
internal class HostUsage(private val now: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private val mutex = Mutex()
    private var cached: List<Json>? = null
    private var mode: HostUsageMode? = null
    private var fetchedAt = 0L
    var revision by mutableIntStateOf(0)
        private set

    fun invalidate() {
        revision++
        cached = null
    }

    suspend fun load(
        source: HostUsageMode,
        force: Boolean,
        enabled: suspend () -> Boolean,
        request: suspend (String, Json) -> Json,
    ): List<Json>? = mutex.withLock {
        val start = revision
        if (!force && mode == source && now() - fetchedAt in 0L until 60_000L) {
            cached?.let { return@withLock it }
        }
        cached = null
        if (!enabled() || start != revision) return@withLock null
        val entries = when (source) {
            HostUsageMode.Reports -> request(
                "usage.list_reports.request", json("forceRefresh" to force),
            ).rows("reports")
            HostUsageMode.Providers -> request("provider.usage.list.request", Json()).legacyUsageReports()
        }
        if (start != revision) return@withLock null
        mode = source
        fetchedAt = now()
        cached = entries
        entries
    }
}

internal suspend fun PaseoModel.loadHostUsage(client: Daemon, force: Boolean = false): Boolean {
    if (daemon !== client) return false
    val source = info.hostUsageMode()
    if (source == null) {
        client.hostUsage.invalidate()
        reports = emptyList()
        return false
    }
    fun current() = daemon === client && source == info.hostUsageMode()
    val entries = client.hostUsage.load(source, force, enabled = {
        current() && client.usageEnabled(info) && current()
    }) { type, args ->
        client.rpc(type, args, 90000, collectUsage = true)
    }
    if (!current()) return false
    reports = entries.orEmpty()
    return entries != null
}

@Composable
internal fun HostQuota(m: PaseoModel, client: Daemon, refresh: Int = 0) {
    val mode = m.info.hostUsageMode() ?: return
    if (client !== m.daemon) return
    key(client, mode, client.hostUsage.revision) {
        var retry by remember { mutableIntStateOf(0) }
        var busy by remember { mutableStateOf(true) }
        var failure by remember { mutableStateOf(false) }
        var enabled by remember { mutableStateOf(false) }
        LaunchedEffect(refresh, retry) {
            busy = true
            failure = false
            try {
                enabled = m.loadHostUsage(client, refresh > 0 || retry > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure = true
            } finally {
                busy = false
            }
        }
        when {
            busy -> BusyLine(Modifier.fillMaxWidth())
            failure -> Line(I.Refresh, ui("重试"), ui("无法读取额度")) { retry++ }
            !enabled -> Hint(ui("主机已关闭用量统计"), Modifier.padding(16.dp))
            m.reports.isEmpty() -> Hint(ui("暂无用量记录"), Modifier.padding(16.dp))
        }
        if (enabled) m.reports.forEach { entry ->
            val provider = entry.str("sourceId", entry.id)
            Spacer(Modifier.height(10.dp))
            ProviderQuota(entry, provider, provider, inset = false)
        }
    }
}
