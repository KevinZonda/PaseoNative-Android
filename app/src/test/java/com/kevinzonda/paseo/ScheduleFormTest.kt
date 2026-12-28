package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.scheduleRoots
import com.kevinzonda.paseo.core.protocol.scheduleRuns
import com.kevinzonda.paseo.feature.tools.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ScheduleFormTest {
    private val agent = "84e2d6c3-d46a-457b-8579-b9ce497cf7e9"
    private val project = ScheduleProject("/repo", "codex", "test", "review", "high", false, true)
    private val form = ScheduleForm("Daily", "check", "5", true, "0 9 * * 1-5", timezone = "UTC", project = project)
    private fun stored() = form.request(null, true).put("id", "original")

    @Test fun createsAProjectTargetWithExplicitLifecycleAndRunLimit() {
        val args = form.request(null, true)
        val target = args.obj("target")
        assertEquals("new-agent", target.str("type"))
        val config = target.obj("config")
        assertEquals("/repo", config.str("cwd"))
        assertEquals("worktree", config.str("isolation"))
        assertEquals("Daily", config.str("title"))
        assertFalse(config.getBoolean("archiveOnFinish"))
        assertFalse(args.getBoolean("runOnCreate"))
        assertEquals(5, args.getInt("maxRuns"))
        assertEquals(form, ScheduleForm.from(stored()))
        assertTrue(scheduleConfirmed(args, stored()))
        val ignored = stored()
        ignored.obj("target").obj("config").remove("archiveOnFinish")
        assertFalse(scheduleConfirmed(args, ignored))
    }

    @Test fun updatesOnlyChangedValuesAndClearsExplicitly() {
        val old = stored()
        val project2 = project.copy(cwd = "/other", model = "", mode = "", thinking = "", archive = true, worktree = false)
        val args = form.copy(name = "", limit = "", project = project2).request(old, true)
        assertEquals("original", args.getString("scheduleId"))
        for (key in listOf("maxRuns", "name")) assertEquals(Json.NULL, args.get(key))
        for (key in listOf("target", "runOnCreate", "cadence", "prompt")) assertFalse(args.has(key))
        val config = args.getJSONObject("newAgentConfig")
        assertEquals("/other", config.getString("cwd"))
        assertTrue(config.getBoolean("archiveOnFinish"))
        assertEquals("local", config.getString("isolation"))
        for (key in listOf("model", "modeId", "thinkingOptionId")) assertEquals(Json.NULL, config.get(key))
        assertFalse(scheduleConfirmed(args, old))
        val result = form.copy(name = "", limit = "", project = project2).request(null, true).put("id", "original")
        assertTrue(scheduleConfirmed(args, result))
        assertFalse(scheduleConfirmed(args, result.put("id", "different")))
    }

    @Test fun cadenceKeepsFractionalSecondsAndWholeMinutesInBothLists() {
        fun label(ms: Long) = ScheduleForm.from(json("cadence" to json("type" to "every", "everyMs" to ms)))
            .cadenceLabel()
        assertEquals("每 45.5 秒", label(45500))
        assertEquals("每 90 秒", label(90000))
        assertEquals("每 0.001 秒", label(1))
        assertEquals("每 2 分钟", label(120000))
        assertEquals("—", label(0))
        assertEquals("0 9 * * 1-5 (UTC)", ScheduleForm.from(stored()).cadenceLabel())
    }

    @Test fun preservesAgentIdentityAndSubminuteIntervals() {
        val task = ScheduleForm(prompt = "check", timing = "45500", milliseconds = true, agentId = agent)
        val old = task.request(null, false).put("id", "same")
        assertEquals(agent, old.obj("target").getString("agentId"))
        assertFalse(old.has("maxRuns"))
        assertEquals(45500L, old.obj("cadence").getLong("everyMs"))
        val before = ScheduleForm.from(old)
        val update = before.copy(limit = "3").request(old, true)
        assertEquals("same", update.str("scheduleId"))
        assertFalse(update.has("target"))
        assertFalse(update.has("newAgentConfig"))
        assertFalse(update.has("cadence"))
        assertEquals(3, update.getInt("maxRuns"))
        assertThrows(IllegalArgumentException::class.java) { form.request(old, true) }
        assertThrows(IllegalArgumentException::class.java) { task.copy(agentId = "different").request(old, true) }
    }

    @Test fun cronEditPreservesStoredTimezone() {
        val old = stored()
        old.obj("cadence").put("timezone", "Asia/Tokyo")
        val changed = ScheduleForm.from(old).copy(timing = "0 8 * * *")
        assertEquals("Asia/Tokyo", changed.request(old, true).obj("cadence").getString("timezone"))
        old.obj("cadence").remove("timezone")
        assertEquals("UTC", ScheduleForm.from(old).timezone)
        assertFalse(form.copy(timing = "* *").validTiming)
    }

    @Test fun validatesLimitsAndLegacyCapabilities() {
        for (invalid in listOf("0", "-2", "1.2", "1e2", "9007199254740992"))
            assertThrows(IllegalArgumentException::class.java) { form.copy(limit = invalid).request(null, true) }
        val config = form.request(null, false).obj("target").obj("config")
        assertFalse(config.has("archiveOnFinish"))
        assertFalse(config.has("isolation"))
        assertTrue(Json().schedulePermission("automation.manage"))
        val info = json("permissions" to JSONArray(listOf("workspace.read")))
        assertFalse(info.schedulePermission("automation.manage"))
        assertTrue(info.schedulePermission("workspace.read", "hub.execute"))
    }

    @Test fun filtersBlankAndDuplicateProjectRoots() {
        val a = json("projectRootPath" to "/root", "projectKind" to "git")
        val b = json("projectRootPath" to " /root ")
        assertEquals(listOf(a), scheduleRoots(listOf(a, b, Json())))
    }

    @Test fun historyIsNewestFirstAndOpensOnlyMatchingLiveSessions() {
        val previous = json("id" to "before", "agentId" to Json.NULL)
        val current = json("id" to "after", "agentId" to agent, "workspaceId" to "space")
        val runs = scheduleRuns(json("runs" to JSONArray(listOf(previous, current))))
        assertEquals(listOf(current, previous), runs)
        val live = json("id" to agent, "workspaceId" to "space")
        assertNull(scheduleRunAgent(previous, listOf(live)))
        assertNull(scheduleRunAgent(current, emptyList()))
        assertSame(live, scheduleRunAgent(current, listOf(live)))
        assertNull(scheduleRunAgent(current, listOf(live.put("workspaceId", "unrelated"))))
    }
}
