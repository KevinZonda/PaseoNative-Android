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

private fun Map<String, Json>.sessionParent(id: String, serverId: String): String? {
    val agent = get(id) ?: return null
    val parent = agent.parentOn(serverId)
    if (parent.isBlank()) return null
    return parent.takeIf { get(it)?.str("workspaceId") == agent.str("workspaceId") }
}

// A stale directory can contain orphans or cycles. Promote every member of a cycle
// to a root so that changing the sort order never changes which chats are visible.
private fun sessionParents(agents: Map<String, Json>, serverId: String, ids: Set<String>): Map<String, String> {
    val parents = hashMapOf<String, String>()
    for (id in ids) {
        val parent = agents.sessionParent(id, serverId) ?: continue
        if (parent in ids) parents[id] = parent
    }
    if (parents.isEmpty()) return parents
    // Label each node with its first traversal. Only revisiting our own label closes a cycle.
    val visited = hashMapOf<String, String>()
    for (start in ids) {
        if (start !in parents || start in visited) continue
        var next: String? = start
        while (next != null && visited.putIfAbsent(next, start) == null) next = parents[next]
        if (next != null && visited[next] == start) {
            while (next != null) next = parents.remove(next)
        }
    }
    return parents
}

internal fun sessionRoots(agents: Map<String, Json>, serverId: String): Set<String> =
    agents.keys - sessionParents(agents, serverId, agents.keys).keys

internal fun sessionAncestors(agents: Map<String, Json>, serverId: String, id: String): List<String> {
    // Highlighting one hidden tab only needs its own path through the directory.
    val path = linkedSetOf(id)
    var current = id
    while (true) {
        val parent = agents.sessionParent(current, serverId) ?: return path.drop(1)
        // The first cycle member is a root, even if it is the selected tab itself.
        if (!path.add(parent)) return path.take(path.indexOf(parent) + 1).drop(1)
        current = parent
    }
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
    val ids = hashSetOf<String>()
    val otherKeys = hashSetOf<String>()
    val unique = tabs.filter { if (it.kind == TabKind.Agent) ids.add(it.id) else otherKeys.add(it.key) }
    val parents = sessionParents(agents, serverId, ids)
    if (parents.isEmpty()) return unique.mapIndexed { index, tab ->
        SessionTreeRow(tab, 0, 0, null, index == unique.lastIndex)
    }
    val children = unique.groupBy { if (it.kind == TabKind.Agent) parents[it.id] else null }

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
