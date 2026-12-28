package com.kevinzonda.paseo.navigation

import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.notifications.Attention
import kotlin.math.roundToInt
import org.json.JSONArray

// Agent and workspace subscriptions need the same scope so moves and reconnects agree.
internal fun Json.applyDirectoryScope(work: Boolean, info: Json) {
    if (!work) put("scope", "active")
    if (info.supportsBackgroundDirectory()) put("includeBackground", true)
}

internal fun Json.supportsBackgroundDirectory(): Boolean {
    val features = obj("features")
    return features.optBoolean("backgroundWorkspaces") || features.optBoolean("backgroundAgents")
}

internal fun List<Json>.foregroundSpaces() =
    filterNot { it.optBoolean("internal") || it.optBoolean("background") }

internal enum class NavigationFilter(private val source: String) {
    All("全部会话"),
    Active("正在运行"),
    Waiting("等待中"),
    Approval("等待批准"),
    Attention("有新消息"),
    Background("后台会话"),
    Cached("离线可读");

    val label get() = ui(source)

    fun accepts(a: Json, cached: Set<String>, workspace: Json? = null): Boolean {
        if (a.optBoolean("internal") || workspace?.optBoolean("internal") == true) return false
        val background = a.optBoolean("background") || workspace?.optBoolean("background") == true
        if (background != (this == Background)) return false
        return when (this) {
            All, Background -> true
            Cached -> a.id in cached
            Active -> navigationStatus(a) == "running"
            Waiting -> navigationStatus(a) == "waiting"
            Approval -> navigationStatus(a) == "approval"
            Attention -> a.optBoolean("requiresAttention")
        }
    }
}

internal fun navigationShortcuts(hosts: List<HostSession>, filter: NavigationFilter): List<NavigationFilter> {
    if (hosts.any { it.daemon != null })
        return listOf(NavigationFilter.All, NavigationFilter.Active, NavigationFilter.Approval)
    // Keep a selected live filter reachable when the last host goes offline.
    return buildList {
        add(NavigationFilter.All)
        if (hosts.any { it.cachedIds.isNotEmpty() } || filter == NavigationFilter.Cached)
            add(NavigationFilter.Cached)
        if (filter == NavigationFilter.Active || filter == NavigationFilter.Approval) add(filter)
    }
}

internal fun navigationCounts(hosts: List<HostSession>, query: String = ""): List<Pair<NavigationFilter, Int>> {
    val showBackground = hosts.any { owner ->
        owner.info.supportsBackgroundDirectory() || owner.spaces.any { it.optBoolean("background") } ||
            owner.agents.any { it.optBoolean("background") }
    }
    val options = NavigationFilter.entries.filter { it != NavigationFilter.Background || showBackground }
    val totals = IntArray(NavigationFilter.entries.size)
    for (owner in hosts) {
        val spaces = owner.workspacesById
        val cached = owner.cachedIds
        val hidden = owner.hiddenWorkspaces
        val needle = owner.navigationNeedle(query)
        val matchingSpaces = mutableMapOf<String, Boolean>()
        for (agent in owner.agents) {
            val id = agent.str("workspaceId")
            if (id in hidden) continue
            val workspace = spaces[id]
            if (needle.isNotEmpty()) {
                val matched = matchingSpaces.getOrPut(id) {
                    workspace?.matchesNavigationSpace(needle) ?: ui("其他会话").contains(needle, true)
                }
                if (!matched && !agent.matchesNavigationAgent(needle)) continue
            }
            for (option in options)
                if (option.accepts(agent, cached, workspace)) totals[option.ordinal]++
        }
    }
    return options.map { it to totals[it.ordinal] }
}

// An explicit zero supersedes legacy counts. A heartbeat alone is not a wait.
internal val Json.waitingCount: Int
    get() {
        if (!isNull("waitingOn")) return optInt("waitingOn", 0)
        val work = optJSONObject("backgroundWork") ?: return 0
        return work.optInt("runningCount", work.optInt("count", 0))
    }

internal fun navigationStatus(a: Json): String {
    val attention = a.optBoolean("requiresAttention")
    return when {
        a.optJSONArray("pendingPermissions")?.length()?.let { it > 0 } == true ||
            a.str("attentionReason") == "permission" -> "approval"
        attention && a.str("attentionReason") == "error" -> "error"
        a.busy -> "running"
        a.waitingCount > 0 || a.str("status") == "waiting" -> "waiting"
        a.str("status") == "error" -> "error"
        attention -> "unread"
        a.str("status") == "closed" -> "completed"
        else -> "idle"
    }
}

internal fun waitingLabel(count: Int) =
    if (count > 0) ui("等待中 {0}", count) else ui("等待中")

internal fun Json.workspaceWaitingLabel(): String? =
    if (str("status") == "waiting" || waitingCount > 0) waitingLabel(waitingCount) else null

internal fun navigationStatusLabel(status: String, agent: Json) =
    when (status) {
        "approval" -> ui("等待批准")
        "running" -> ui("正在运行")
        "waiting" -> waitingLabel(agent.waitingCount)
        "error" -> ui("出错")
        "unread" -> ui("有新消息")
        "completed" -> ui("已结束")
        else -> ui("空闲")
    }

internal data class NavigationWorkspace(val workspace: Json, val agents: List<Json>)

internal data class NavigationProject(
    val key: String,
    val name: String,
    val workspaces: List<NavigationWorkspace>,
) {
    val count = workspaces.sumOf { it.agents.size }
    val first
        get() = workspaces.first().workspace

    val nested
        get() = workspaces.size > 1 || (first.id.isNotEmpty() && first.title != name)
}

internal fun HostSession.navigationNeedle(query: String) =
    query.trim().let { if (host.name.contains(it, true)) "" else it }

private fun Json.matchesNavigationSpace(needle: String) =
    str("projectDisplayName", title).contains(needle, true) || title.contains(needle, true) ||
        str("branch").contains(needle, true) || cwd.contains(needle, true) ||
        values("labels").any { it.contains(needle, true) }

private fun Json.matchesNavigationAgent(needle: String) =
    title.contains(needle, true) || str("model").contains(needle, true) ||
        str("provider").contains(needle, true) || cwd.contains(needle, true)

internal fun navigationProjects(
    spaces: List<Json>,
    agents: List<Json>,
    cached: Set<String>,
    query: String,
    filter: NavigationFilter,
    hidden: Set<String> = emptySet(),
): List<NavigationProject> {
    val needle = query.trim()
    val workspaces = spaces.associateBy { it.id }
    val bySpace =
        agents
            .asSequence()
            .filter {
                val id = it.str("workspaceId")
                id !in hidden && filter.accepts(it, cached, workspaces[id])
            }
            .groupBy { it.str("workspaceId") }
            .toMutableMap()
    val projects = linkedMapOf<String, MutableList<NavigationWorkspace>>()
    val names = mutableMapOf<String, String>()
    fun add(key: String, w: Json, name: String, rows: List<Json>) {
        val matches = needle.isEmpty() || w.matchesNavigationSpace(needle)
        val visible = if (matches) rows else rows.filter { it.matchesNavigationAgent(needle) }
        if (visible.isEmpty()) {
            if (!matches || w.id.isEmpty() || w.optBoolean("internal")) return
            val emptyFilter = if (w.optBoolean("background")) NavigationFilter.Background else NavigationFilter.All
            if (filter != emptyFilter) return
        }
        projects.getOrPut(key) { mutableListOf() }.add(NavigationWorkspace(w, visible))
        names[key] = name
    }
    spaces
        .filterNot { it.id in hidden }
        .sortedByDescending { it.str("pinnedAt") }
        .forEach { w ->
            add(
                projectKey(w),
                w,
                w.str("projectDisplayName", w.title),
                bySpace.remove(w.id).orEmpty(),
            )
        }
    if (bySpace.isNotEmpty()) add("other", json("name" to ui("其他会话")), ui("其他会话"), bySpace.values.flatten())
    return projects.map { (key, items) -> NavigationProject(key, names.getValue(key), items) }
}

private fun projectKey(w: Json) =
    w.str("projectId").let { if (it.isEmpty()) "workspace/" + w.id else "project/$it" }

internal fun projectInitial(title: String): String {
    val text = title.trim()
    if (text.isEmpty()) return "?"
    val cp = text.codePointAt(0)
    return String(Character.toChars(Character.toUpperCase(cp)))
}

internal data class NavigationQuota(
    val name: String,
    val provider: String,
    val account: String,
    val labels: List<QuotaValue>,
) {
    val summary
        get() = labels.filter { it.summary }.ifEmpty { labels.take(1) }
}

internal data class QuotaValue(
    val name: String,
    val short: String,
    val used: Int,
    val summary: Boolean,
)

private fun Json.numberOrNull(field: String) =
    (opt(field) as? Number)?.toDouble()?.takeIf { it.isFinite() }

internal fun navigationQuotas(reports: List<Json>): List<NavigationQuota> =
    reports
        .mapNotNull { entry ->
            val report = entry.obj("report")
            if (report.str("status") != "available" || !entry.optBoolean("defaultEnabled", true))
                return@mapNotNull null
            val windows =
                report.rows("windows").mapNotNull window@{ w ->
                    val used =
                        w.numberOrNull("usedPct")
                            ?: w.numberOrNull("remainingPct")?.let { 100 - it }
                            ?: return@window null
                    val name = w.str("label", w.id)
                    QuotaValue(
                        name,
                        w.str("shortLabel", name),
                        used.coerceIn(0.0, 100.0).roundToInt(),
                        w.optBoolean("summary"),
                    )
                }
            val balances =
                report.rows("balances").mapNotNull balance@{ b ->
                    val limit = b.numberOrNull("limit")?.takeIf { it > 0 } ?: return@balance null
                    val used =
                        b.numberOrNull("used")
                            ?: b.numberOrNull("remaining")?.let { limit - it }
                            ?: return@balance null
                    val name = b.str("label", b.id)
                    QuotaValue(
                        name,
                        b.str("shortLabel", name),
                        (used / limit * 100).coerceIn(0.0, 100.0).roundToInt(),
                        false,
                    )
                }
            val labels = windows + balances
            if (labels.isEmpty()) return@mapNotNull null
            NavigationQuota(
                entry.str("sourceLabel", entry.str("sourceId")),
                // The daemon's optional icon is SVG markup. Local marks are keyed by source ID.
                entry.str("sourceId", entry.str("sourceLabel")),
                entry.obj("account").str("label"),
                labels,
            )
        }
        .sortedWith(compareBy({ it.name }, { it.account }))

private fun readNavigationKeys(m: PaseoModel, key: String): List<String> = runCatching {
    val data = JSONArray(m.storage.load(key).ifBlank { "[]" })
    List(data.length()) { data.optString(it) }.filter { it.isNotBlank() }.distinct()
}
    .getOrDefault(emptyList())

internal fun readNavigationFolds(m: PaseoModel, host: String): Set<String> {
    // Earlier builds persisted folded workspace IDs; a project now owns the fold state.
    val legacy = m.prefs.getStringSet("fold/$host", null)
    if (legacy != null)
        return m.spaces.filter { it.id in legacy }.mapTo(mutableSetOf(), ::projectKey)
    return readNavigationKeys(m, "nav-fold/$host").toSet()
}

internal fun saveNavigationFolds(m: PaseoModel, host: String, keys: Set<String>) {
    if (m.active?.uid != host) return
    runCatching {
        m.storage.save("nav-fold/$host", if (keys.isEmpty()) "" else JSONArray(keys).toString())
        m.prefs.edit().remove("fold/$host").apply()
    }
        .onFailure { m.error = ui("无法保存折叠状态") }
}

internal fun readNavigationTabs(m: PaseoModel, host: String) = readNavigationKeys(m, "tabs/$host")

fun forgetNavigationHost(m: PaseoModel, host: String) {
    m.prefs
        .edit()
        .remove("tabs/$host")
        .remove("work-tabs/$host")
        .remove("nav-fold/$host")
        .remove("fold/$host")
        .apply()
}
