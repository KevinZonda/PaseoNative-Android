package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui

internal enum class ScheduleAction(val method: String, val timeoutMs: Long = 30_000L) {
    Pause("schedule/pause"),
    Resume("schedule/resume"),
    Delete("schedule/delete"),
    RunOnce("schedule/run-once", 3_600_000L);

    fun verify(id: String, reply: Json) {
        val confirmed = if (this == Delete) reply.str("scheduleId") else reply.obj("schedule").id
        check(confirmed == id) { ui("主机未确认计划任务，请刷新") }
    }
}

// The editor must distinguish a malformed response from an empty list before allowing a
// retry. Read-only status panels can simply hide missing schedules on older daemons.
internal suspend fun Daemon.readHostSchedules(strict: Boolean = false): List<Json> {
    val reply = rpc("schedule/list")
    return if (strict) reply.getJSONArray("schedules").objects() else reply.rows("schedules")
}

internal fun scheduleRoots(projects: List<Json>) =
    projects.filter { it.str("projectRootPath").isNotBlank() }
        .distinctBy { it.str("projectRootPath").trim() }

// schedule/logs returns chronological order.
internal fun scheduleRuns(response: Json) = response.rows("runs").asReversed()

internal suspend fun Daemon.scheduleHistory(id: String): List<Json> =
    scheduleRuns(rpc("schedule/logs", json("scheduleId" to id)))

internal suspend fun Daemon.performSchedule(id: String, action: ScheduleAction) {
    val result = rpc(action.method, json("scheduleId" to id), timeout = action.timeoutMs)
    action.verify(id, result)
}

internal suspend fun Daemon.scheduleProjects() = scheduleRoots(listProjects())

internal suspend fun Daemon.scheduleProviders(cwd: String) =
    providerSnapshot(cwd).rows("entries").filter {
        it.optBoolean("enabled", true) && it.str("status") == "ready"
    }
