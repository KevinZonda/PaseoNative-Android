package com.kevinzonda.paseo.core.protocol

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.kevinzonda.paseo.core.network.*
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

internal suspend fun Daemon.readHostUsage(
    source: HostUsageMode,
    force: Boolean,
    enabled: suspend () -> Boolean,
) = hostUsage.load(source, force, enabled) { type, args ->
    rpc(type, args, 90000, collectUsage = true)
}
