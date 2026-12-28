package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import org.json.JSONArray

internal suspend fun Daemon.subscribeTimeline(agent: String): String {
    val ids = JSONArray()
    if (agent.isNotEmpty()) ids.put(agent)
    return rpc("agent.timeline.set_subscription.request", json("agentIds" to ids)).str("subscriptionId")
}

// The host uses a different page size for initial paint, scrollback and reconnect catch-up.
internal enum class TimelinePage(val direction: String, val limit: Int) {
    Tail("tail", 80), Before("before", 60), After("after", 100);

    fun fields(agent: String, cursor: Json?) = json(
        "agentId" to agent,
        "direction" to direction,
        "cursor" to cursor,
        "limit" to limit,
        "projection" to "projected",
    )
}

internal suspend fun Daemon.timelinePage(agent: String, page: TimelinePage, cursor: Json? = null) =
    rpc("fetch_agent_timeline_request", page.fields(agent, cursor))

internal suspend fun Daemon.searchTimeline(agent: String, query: String, cursor: Long?): Json {
    val request = json("agentId" to agent)
    return if (query.isEmpty()) rpc("agent.timeline.list_prompts.request", request)
    else {
        request.put("query", query)
        if (cursor != null) request.put("cursor", cursor)
        rpc("agent.timeline.search.request", request)
    }
}
