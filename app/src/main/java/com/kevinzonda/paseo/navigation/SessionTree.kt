package com.kevinzonda.paseo.navigation

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.parentOn
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab

internal data class SessionTreeRow(
    val tab: WorkspaceTab,
    val depth: Int,
    val childCount: Int,
    val attention: Json?,
    val lastSibling: Boolean,
)

// A stale directory can contain orphans or cycles. Promote every member of a cycle
// to a root so that changing the sort order never changes which chats are visible.
private fun sessionParents(agents: Map<String, Json>, serverId: String): Map<String, String> {
    val parents = mutableMapOf<String, String>()
    for ((id, agent) in agents) {
        val parent = agent.parentOn(serverId)
        if (parent.isBlank()) continue
        if (agents[parent]?.str("workspaceId") == agent.str("workspaceId")) parents[id] = parent
    }
    val checked = mutableSetOf<String>()
    for (start in agents.keys) {
        if (start !in parents || start in checked) continue
        val path = mutableSetOf<String>()
        var next: String? = start
        while (next != null && next !in checked && path.add(next)) next = parents[next]
        if (next != null && next in path) {
            while (next != null) next = parents.remove(next)
        }
        checked.addAll(path)
    }
    return parents
}

internal fun sessionRoots(agents: Map<String, Json>, serverId: String): Set<String> =
    agents.keys - sessionParents(agents, serverId).keys

internal fun sessionAncestors(agents: Map<String, Json>, serverId: String, id: String): List<String> {
    val parents = sessionParents(agents, serverId)
    return generateSequence(parents[id]) { parents[it] }.toList()
}

private val attentionOrder = listOf("approval", "error", "running", "waiting", "unread")

internal fun sessionAttention(agents: Iterable<Json>): Json? {
    var best: Json? = null
    var priority = attentionOrder.size
    for (agent in agents) {
        val rank = attentionOrder.indexOf(navigationStatus(agent))
        if (rank == 0) return agent
        if (rank in 1 until priority) {
            best = agent
            priority = rank
        }
    }
    return best
}

// The caller supplies open tabs followed by history. Grouping changes only the
// sidebar projection, preserving the original order within each sibling group.
internal fun sessionTree(
    tabs: List<WorkspaceTab>,
    agents: Map<String, Json>,
    serverId: String,
    expanded: Set<String>,
): List<SessionTreeRow> {
    val ids = tabs.filter { it.kind == TabKind.Agent }.mapTo(mutableSetOf()) { it.id }
    val parents = sessionParents(agents.filterKeys { it in ids }, serverId)
    val children = tabs.distinctBy { it.key }.groupBy { if (it.kind == TabKind.Agent) parents[it.id] else null }

    // Traverse hidden descendants once, stopping as soon as an approval is found.
    fun descendants(first: List<WorkspaceTab>) = sequence {
        val queue = ArrayDeque(first)
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst().id
            agents[id]?.let { yield(it) }
            queue.addAll(children[id].orEmpty())
        }
    }

    val rows = mutableListOf<SessionTreeRow>()
    val levels = ArrayDeque<Iterator<WorkspaceTab>>()
    levels.addLast(children[null].orEmpty().iterator())
    while (levels.isNotEmpty()) {
        val level = levels.last()
        if (!level.hasNext()) {
            levels.removeLast()
            continue
        }
        val tab = level.next()
        val nested = if (tab.kind == TabKind.Agent) children[tab.id].orEmpty() else emptyList()
        val open = nested.isNotEmpty() && tab.id in expanded
        val attention = if (open || nested.isEmpty()) null else sessionAttention(descendants(nested).asIterable())
        rows.add(SessionTreeRow(tab, levels.size - 1, nested.size, attention, !level.hasNext()))
        if (open) levels.addLast(nested.iterator())
    }
    return rows
}
