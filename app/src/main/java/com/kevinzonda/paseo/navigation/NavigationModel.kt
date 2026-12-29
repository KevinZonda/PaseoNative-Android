package com.kevinzonda.paseo.navigation

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.storage.Storage
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.notifications.Attention
import com.kevinzonda.paseo.feature.workspace.WorkspaceGroup
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
        val scope = a.navigationScope(workspace) ?: return false
        if (scope == Background) return this == Background
        return when (this) {
            All -> true
            Background -> false
            Cached -> a.id in cached
            Active, Waiting, Approval -> a.statusFilter() == this
            Attention -> a.optBoolean("requiresAttention")
        }
    }
}

private fun Json.navigationScope(workspace: Json?): NavigationFilter? = when {
    optBoolean("internal") || workspace?.optBoolean("internal") == true -> null
    optBoolean("background") || workspace?.optBoolean("background") == true -> NavigationFilter.Background
    else -> NavigationFilter.All
}

private fun Json.statusFilter(): NavigationFilter? = when (navigationStatus(this)) {
    "running" -> NavigationFilter.Active
    "waiting" -> NavigationFilter.Waiting
    "approval" -> NavigationFilter.Approval
    else -> null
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

internal class NavigationCounts(var showBackground: Boolean = false) {
    private val totals = IntArray(NavigationFilter.entries.size)

    fun add(agent: Json, scope: NavigationFilter, cached: Set<String>) {
        totals[scope.ordinal]++
        if (scope == NavigationFilter.Background) return
        // Status buckets are exclusive. Attention and offline access can overlap any of them.
        agent.statusFilter()?.let { totals[it.ordinal]++ }
        if (agent.optBoolean("requiresAttention")) totals[NavigationFilter.Attention.ordinal]++
        if (agent.id in cached) totals[NavigationFilter.Cached.ordinal]++
    }

    fun add(other: NavigationCounts) {
        showBackground = showBackground || other.showBackground
        for (i in totals.indices) totals[i] += other.totals[i]
    }

    fun options() = NavigationFilter.entries.mapNotNull {
        if (it == NavigationFilter.Background && !showBackground) null else it to totals[it.ordinal]
    }
}

internal fun navigationCounts(hosts: List<HostSession>, query: String = ""): List<Pair<NavigationFilter, Int>> {
    val counts = NavigationCounts(hosts.any { owner ->
        owner.info.supportsBackgroundDirectory() || owner.spaces.any { it.optBoolean("background") } ||
            owner.agents.any { it.optBoolean("background") }
    })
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
            val scope = agent.navigationScope(workspace) ?: continue
            if (needle.isNotEmpty()) {
                val matched = matchingSpaces.getOrPut(id) {
                    workspace?.matchesNavigationSpace(needle) ?: ui("其他会话").contains(needle, true)
                }
                if (!matched && !agent.matchesNavigationAgent(needle)) continue
            }
            counts.add(agent, scope, cached)
        }
    }
    return counts.options()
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
        "sending" -> ui("正在发送")
        "send_failed" -> ui("发送") + " · " + ui("失败")
        "approval" -> ui("等待批准")
        "running" -> ui("正在运行")
        "waiting" -> waitingLabel(agent.waitingCount)
        "error" -> ui("出错")
        "unread" -> ui("有新消息")
        "completed" -> ui("已结束")
        else -> ui("空闲")
    }

internal data class NavigationWorkspace(val workspace: Json, val agents: List<Json>) {
    // The lazy list DSL runs for the whole directory. Retain only the latest tab projection.
    private var tabs: WorkspaceGroup? = null
    private var summary: WorkspaceSummaryRow? = null

    fun summary(saved: WorkspaceGroup, serverId: String): WorkspaceSummaryRow {
        summary?.let { if (tabs == saved && it.serverId == serverId) return it }
        return workspaceSummary(this, saved, serverId).also {
            tabs = saved
            summary = it
        }
    }
}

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
): List<NavigationProject> =
    NavigationProjection(query.trim(), filter, cached).projects(spaces, agents, hidden)

// Keep one directory projection per host across drawer mounts. Search belongs to the
// current panel only: typing shouldn't evict the normal list or retain query text.
internal class HostNavigationProjection {
    private var directory: NavigationProjection? = null

    // Build an unpublished projection on immutable snapshots. If the drawer opens
    // mid-flight, its live projection always wins. Never move the tab book off main.
    suspend fun prepare(
        owner: HostSession,
        filter: NavigationFilter,
        folded: Set<String>,
        active: () -> Boolean,
        groupFor: (String) -> WorkspaceGroup,
    ) {
        if (directory != null) return
        val spaces = owner.spaces
        val agents = owner.agents
        // Don't speculatively duplicate a large directory if the user opens it mid-build.
        if (spaces.size + agents.size !in 1..4096) return
        val hidden = owner.hiddenWorkspaces.toSet()
        val cached = if (filter == NavigationFilter.Cached) owner.cachedIds else emptySet()
        val seed = NavigationProjection("", filter, cached)
        fun current() = directory == null && active() && spaces === owner.spaces && agents === owner.agents &&
            hidden == owner.hiddenWorkspaces && seed.matches(filter, cached, false) &&
            (filter != NavigationFilter.Cached || cached === owner.cachedIds)

        val projects = withContext(Dispatchers.Default) { seed.projects(spaces, agents, hidden) }
        if (!current()) return
        if (filter == NavigationFilter.All) {
            val server = owner.info.str("serverId", owner.host.endpoint.id)
            // Bound speculative tab lookups to the first screen, even with many folded projects.
            val rows = projects.asSequence().take(16).filterNot { it.key in folded }
                .flatMap { it.workspaces.asSequence() }.take(16).filter { it.workspace.id.isNotBlank() }
                .map { it to groupFor(it.workspace.id) }.toList()
            withContext(Dispatchers.Default) { rows.forEach { (row, group) -> row.summary(group, server) } }
        }
        if (current()) directory = seed
    }

    fun get(needle: String, filter: NavigationFilter, cached: Set<String>, split: Boolean): NavigationProjection {
        if (needle.isNotEmpty()) return NavigationProjection(needle, filter, cached, split)
        directory?.let { if (it.matches(filter, cached, split)) return it }
        return NavigationProjection("", filter, cached, split).also { directory = it }
    }
}

// Incoming JSON rows are immutable snapshots.
// A directory event can reorder rows across workspaces without changing their order within one.
internal class NavigationProjection(
    private val needle: String,
    private val filter: NavigationFilter,
    private val cached: Set<String>,
    private val countFilters: Boolean = false,
) {
    private val locale = uiLocale

    fun matches(filter: NavigationFilter, cached: Set<String>, split: Boolean) =
        this.filter == filter && countFilters == split && locale == uiLocale && this.cached == cached

    private class Section(
        val workspace: Json,
        val rows: List<Json>,
        val visible: NavigationWorkspace?,
        val counts: NavigationCounts?,
    )

    private class Directory(
        val spaces: List<Json>,
        val agents: List<Json>,
        val hidden: Set<String>,
        val projects: List<NavigationProject>,
    )

    private var directory: Directory? = null
    private var previous = emptyMap<String, Section>()
    var counts: NavigationCounts? = null
        private set

    private fun section(w: Json, rows: List<Json>): Section {
        val last = previous[w.id]
        if (last != null && last.workspace === w && last.rows == rows) return last
        val counts = if (countFilters) NavigationCounts() else null
        val matches = needle.isEmpty() || w.matchesNavigationSpace(needle)
        val visible = rows.filter { agent ->
            if (!matches && !agent.matchesNavigationAgent(needle)) return@filter false
            if (counts != null) agent.navigationScope(w)?.let { counts.add(agent, it, cached) }
            filter.accepts(agent, cached, w)
        }
        val emptyFilter = if (w.optBoolean("background")) NavigationFilter.Background else NavigationFilter.All
        val keepEmpty = matches && w.id.isNotEmpty() && !w.optBoolean("internal") && filter == emptyFilter
        val item = if (visible.isNotEmpty() || keepEmpty) NavigationWorkspace(w, visible) else null
        return Section(w, rows, item, counts)
    }

    fun projects(
        spaces: List<Json>, agents: List<Json>, hidden: Set<String> = emptySet(),
    ): List<NavigationProject> {
        directory?.let {
            if (it.spaces === spaces && it.agents === agents && it.hidden == hidden) return it.projects
        }
        val totals = if (countFilters) NavigationCounts(
            spaces.any { it.optBoolean("background") } || agents.any { it.optBoolean("background") }
        ) else null
        val bySpace = agents.groupBy { it.str("workspaceId") }.toMutableMap()
        val next = mutableMapOf<String, Section>()
        val projects = linkedMapOf<String, MutableList<NavigationWorkspace>>()
        val names = mutableMapOf<String, String>()
        for (w in spaces.sortedByDescending { it.str("pinnedAt") }) {
            val rows = bySpace.remove(w.id).orEmpty()
            if (w.id in hidden) continue
            val section = section(w, rows)
            next[w.id] = section
            section.counts?.let { totals?.add(it) }
            val item = section.visible ?: continue
            val key = projectKey(w)
            projects.getOrPut(key) { mutableListOf() }.add(item)
            names[key] = w.str("projectDisplayName", w.title)
        }
        // Unknown workspaces share a row, ordered by the first eligible agent in each.
        if (bySpace.isNotEmpty()) {
            val title = ui("其他会话")
            val matches = needle.isEmpty() || title.contains(needle, true)
            val other = agents.asSequence().filter { agent ->
                val id = agent.str("workspaceId")
                if (id !in bySpace || id in hidden) return@filter false
                if (totals != null && (matches || agent.matchesNavigationAgent(needle)))
                    agent.navigationScope(null)?.let { totals.add(agent, it, cached) }
                filter.accepts(agent, cached)
            }.groupBy { it.str("workspaceId") }.values.flatten()
            val visible = if (matches) other else other.filter { it.matchesNavigationAgent(needle) }
            if (visible.isNotEmpty()) {
                projects["other"] = mutableListOf(NavigationWorkspace(json("name" to title), visible))
                names["other"] = title
            }
        }
        previous = next
        counts = totals
        return projects.map { (key, items) -> NavigationProject(key, names.getValue(key), items) }.also {
            // A pending-archive key view also retains its undo objects and daemon.
            directory = Directory(spaces, agents, hidden.toSet(), it)
        }
    }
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

private fun readNavigationKeys(storage: Storage, key: String): List<String> = runCatching {
    val data = JSONArray(storage.load(key).ifBlank { "[]" })
    List(data.length()) { data.optString(it) }.filter { it.isNotBlank() }.distinct()
}
    .getOrDefault(emptyList())

// Home and the chat drawer can coexist. Keep their choices outside either composition
// and don't prune IDs when a search, offline snapshot or partial refresh hides rows.
internal class WorkspaceExpansion(private val m: PaseoModel) {
    private val cache = mutableMapOf<String, MutableState<Set<String>>>()

    // Avoid synchronous keystore reads on the first layout. Legacy project folding
    // still needs the latest live workspace list, so leave its migration to folded().
    suspend fun prepare(owner: HostSession): Set<String> {
        val host = owner.host.uid
        val missing = listOf("nav-expanded/$host", "nav-parents/$host", "nav-fold/$host")
            .filterNot(cache::containsKey)
        val folds = "nav-fold/$host"
        if (missing.isEmpty()) return cache[folds]?.value.orEmpty()
        val storage = m.storage
        val loaded = withContext(Dispatchers.IO) {
            missing.filterNot { it == folds && storage.prefs.contains("fold/$host") }
                .associateWith { readNavigationKeys(storage, it).toSet() }
        }
        if (m.activeSession !== owner || m.pool[host] !== owner) return emptySet()
        for ((key, keys) in loaded) cache.getOrPut(key) { mutableStateOf(keys) }
        return cache[folds]?.value.orEmpty()
    }

    private fun expanded(host: String) = cache.getOrPut("nav-expanded/$host") {
        mutableStateOf(readNavigationKeys(m.storage, "nav-expanded/$host").toSet())
    }

    private fun parents(host: String) = cache.getOrPut("nav-parents/$host") {
        mutableStateOf(readNavigationKeys(m.storage, "nav-parents/$host").toSet())
    }

    fun expandedParents(host: String) = parents(host).value

    fun toggleParent(host: String, agentId: String) {
        if (host.isNotBlank() && agentId.isNotBlank())
            update(parents(host), agentId, "nav-parents/$host")
    }

    private fun folded(host: String) = cache.getOrPut("nav-fold/$host") {
        // Older versions folded workspaces instead of projects.
        val legacy = m.prefs.getStringSet("fold/$host", null)
        val keys = if (legacy == null) readNavigationKeys(m.storage, "nav-fold/$host").toSet()
        else m.pool[host]?.spaces.orEmpty().filter { it.id in legacy }.mapTo(mutableSetOf(), ::projectKey)
        mutableStateOf(keys)
    }

    fun isExpanded(hostId: String, workspaceId: String) = workspaceId in expanded(hostId).value
    fun foldedProjects(hostId: String) = folded(hostId).value

    fun toggle(hostId: String, workspaceId: String) {
        if (hostId.isBlank() || workspaceId.isBlank()) return
        update(expanded(hostId), workspaceId, "nav-expanded/$hostId")
    }

    fun toggleProject(hostId: String, project: String): Set<String> {
        val state = folded(hostId)
        if (m.active?.uid == hostId && update(state, project, "nav-fold/$hostId"))
            m.prefs.edit().remove("fold/$hostId").apply()
        return state.value
    }

    private fun update(state: MutableState<Set<String>>, id: String, key: String): Boolean {
        val current = state.value
        val next = if (id in current) current - id else current + id
        state.value = next
        return runCatching { m.storage.save(key, if (next.isEmpty()) "" else JSONArray(next).toString()) }
            .onFailure { m.error = ui("无法保存折叠状态") }.isSuccess
    }

    fun forget(host: String) {
        cache.remove("nav-expanded/$host")
        cache.remove("nav-parents/$host")
        cache.remove("nav-fold/$host")
    }
}

internal fun readNavigationTabs(m: PaseoModel, host: String) = readNavigationKeys(m.storage, "tabs/$host")

fun forgetNavigationHost(m: PaseoModel, host: String) {
    m.workspaceExpansion.forget(host)
    m.prefs
        .edit()
        .remove("tabs/$host")
        .remove("work-tabs/$host")
        .remove("nav-fold/$host")
        .remove("nav-expanded/$host")
        .remove("nav-parents/$host")
        .remove("fold/$host")
        .apply()
}
