package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.composer.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ComposerLogicTest {
    @Test
    fun usageMustBeReported() {
        assertNull(
            composerUsage(
                json("inputTokens" to 123, "outputTokens" to 77, "contextWindowMaxTokens" to 1000)
            )
        )
        for (max in listOf(0, -1, "100")) assertNull(
            composerUsage(json("contextWindowUsedTokens" to 90, "contextWindowMaxTokens" to max))
        )
        for (invalid in listOf(-1, 0.5, "0")) assertNull(
            composerUsage(
                json("contextWindowUsedTokens" to invalid, "contextWindowMaxTokens" to 100)
            )
        )
    }

    @Test
    fun usageTracksActualWindow() {
        val usage = json("contextWindowUsedTokens" to 0, "contextWindowMaxTokens" to 1000)
        assertEquals(0, composerUsage(usage)!!.percent)
        usage.put("contextWindowUsedTokens", 776)
        assertEquals(78, composerUsage(usage)!!.percent)
        usage.put("contextWindowUsedTokens", 1076)
        assertEquals(108, composerUsage(usage)!!.percent)
        assertEquals(1f, composerUsage(usage)!!.fraction, 0f)
    }

    @Test
    fun actionStates() {
        for (mode in listOf("queue", "steer", "interrupt")) {
            assertEquals(ComposerAction.EMPTY, composerAction(false, false, false, mode))
            assertEquals(ComposerAction.SEND, composerAction(false, false, true, mode))
            assertEquals(ComposerAction.STOP, composerAction(false, true, false, mode))
            assertEquals(ComposerAction.BUSY, composerAction(true, true, false, mode))
            assertEquals(ComposerAction.BUSY, composerAction(true, true, true, mode))
            assertEquals(mode, composerAction(false, true, true, mode).behavior)
        }
        assertEquals(ComposerAction.QUEUE, composerAction(false, true, true, "unknown"))
        assertEquals(SendInteraction.None, ComposerAction.STOP.interaction(true, false))
    }

    @Test
    fun runningSwitchOrRecoveredDraftNeverDefaultsToInterrupt() {
        for (mode in listOf("steer", "interrupt")) {
            assertEquals(ComposerAction.QUEUE, composerAction(false, true, true, mode, switchProvider = true))
            assertEquals(ComposerAction.QUEUE, composerAction(false, true, true, mode, restored = true))
        }
    }

    @Test
    fun queueUnavailableRequiresChoiceAndInterruptAlwaysRequiresConfirmation() {
        assertEquals(SendInteraction.Choose, ComposerAction.QUEUE.interaction(false, false))
        assertEquals(SendInteraction.Unsupported, ComposerAction.QUEUE.interaction(false, true))
        for (canQueue in listOf(false, true)) {
            assertEquals(SendInteraction.Send, ComposerAction.STEER.interaction(canQueue, false))
            assertEquals(SendInteraction.ConfirmInterrupt, ComposerAction.INTERRUPT.interaction(canQueue, false))
            assertEquals(SendInteraction.None, ComposerAction.STEER.interaction(canQueue, true))
            assertEquals(SendInteraction.None, ComposerAction.INTERRUPT.interaction(canQueue, true))
        }
    }

    @Test
    fun steeringReachesTheOrdinaryMessageRpcWithoutChangingDefault() {
        val fields = json()
        val action = ComposerAction.STEER
        assertEquals("send_agent_message_request", composerRequest(fields, json("agentActiveTurnBehaviors" to true), action.behavior!!, null))
        assertEquals("steer", fields.str("activeTurnBehavior"))
        assertEquals(ComposerAction.QUEUE, composerAction(false, true, true, "queue"))
    }

    @Test
    fun mentionsPreserveFollowingText() {
        val text = "检查 @old file\n再看看"
        val token = composerToken(text, 5)!!
        assertEquals("o", token.query)
        assertEquals("检查 @README.md file\n再看看" to 13, token.replace(text, "@README.md"))
        assertEquals(
            "检查，@app/src/ " to 13,
            composerToken("检查，@a", 5)!!.replace("检查，@a", "@app/src/"),
        )
    }

    @Test
    fun commandAndMentionBoundaries() {
        assertTrue(composerToken("/te", 3)!!.command)
        assertEquals("/test " to 6, composerToken("/te", 3)!!.replace("/te", "/test"))
        assertFalse(composerToken("file @", 6)!!.command)
        for (s in listOf("", "@done ", "/test ", "a@b.com", "look /foo", "\n")) assertNull(
            s,
            composerToken(s, s.length),
        )
    }

    @Test
    fun providerQuotaUsesRealWindows() {
        assertNull(quotaUsedPct(json("used" to 33)))
        assertNull(quotaUsedPct(json("remainingPct" to 105)))
        assertNull(quotaUsedPct(json("usedPct" to "45")))
        assertEquals(23.75, quotaUsedPct(json("remainingPct" to 76.25))!!, 0.0)
        assertEquals(72.0, quotaUsedPct(json("usedPct" to 72, "remainingPct" to 50))!!, 0.0)
    }

    @Test
    fun creditsDoNotDefaultToZero() {
        assertNull(quotaRemaining(json("limit" to 100)))
        assertNull(quotaRemaining(json("remaining" to -1)))
        assertEquals(0.0, quotaRemaining(json("remaining" to 0))!!, 0.0)
        assertEquals(18.5, quotaRemaining(json("used" to 1.5, "limit" to 20))!!, 0.0)
        assertEquals(0.2, quotaRemaining(json("remaining" to 0.2, "limit" to 20))!!, 0.0)
    }

    @Test
    fun resetCountdownUsesHostTimestamp() {
        val now = java.time.Instant.parse("2026-12-26T00:15:00Z")
        assertNull(resetCountdown("n/a", now))
        assertEquals("已到重置时间", resetCountdown(now.toString(), now))
        assertEquals("不到 1 分钟后重置", resetCountdown(now.plusSeconds(30).toString(), now))
        assertEquals("10 分钟后重置", resetCountdown(now.plusSeconds(600).toString(), now))
        assertEquals("1 小时 3 分钟后重置", resetCountdown("2026-12-26T09:18:00+08:00", now))
        assertEquals("2 天 1 小时后重置", resetCountdown(now.plusSeconds(49 * 3600).toString(), now))
    }

    @Test
    fun aliasesResolveModelOptions() {
        val fast = json("id" to "fast", "aliases" to JSONArray().put("default"))
        val exact = json("id" to "default")
        assertSame(exact, findComposerModel(listOf(fast, exact), "default"))
        assertSame(fast, findComposerModel(listOf(fast), "default"))
        assertNull(findComposerModel(listOf(fast), "unknown"))
    }
}
