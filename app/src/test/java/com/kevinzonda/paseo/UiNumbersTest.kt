package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.chat.streamStats
import com.kevinzonda.paseo.feature.chat.toolDetails
import org.junit.Assert.assertEquals
import org.junit.Test

class UiNumbersTest {
    @Test fun groupCountsWithoutLosingIntegerPrecision() {
        assertEquals("0", displayCount(0))
        assertEquals("999", displayCount(999))
        assertEquals("1,000", displayCount(1000))
        assertEquals("-1,000", displayCount(-1000))
        assertEquals("9,223,372,036,854,775,807", displayCount(Long.MAX_VALUE))
    }

    @Test fun executionStatsGroupTokensAndPreserveHostMetadata() {
        val usage = json(
            "inputTokens" to 139510,
            "cachedInputTokens" to 139313,
            "outputTokens" to 157,
            "contextWindowUsedTokens" to 139667,
            "contextWindowMaxTokens" to 258400,
            "totalCostUsd" to "1234.0005010",
        )
        val metrics = listOf(
            json("label" to ui("输入 Token"), "value" to "139510"),
            json("label" to "Model", "value" to "gpt-6.3-astra"),
            json("label" to "Request ID", "value" to "123456"),
        )
        assertEquals(
            listOf("139,510", "139,313", "157", "139,667", "258,400", "1,234.0005010", "gpt-6.3-astra", "123456"),
            streamStats(usage, metrics).map { it.second },
        )
        assertEquals(139510, usage.getInt("inputTokens"))
    }

    @Test fun gitCountersKeepTheirSigns() {
        val file = json("additions" to 3000000000L, "deletions" to 1002)
        assertEquals("+3,000,000,000  −1,002", gitLineCounts(file))
        assertEquals("+3,000,000,000 / −1,002", gitLineCounts(file, " / "))
    }

    @Test fun searchCountsLeaveQueryAndOutputAlone() {
        val search = json(
            "type" to "search",
            "query" to "123456",
            "numFiles" to 1234,
            "numMatches" to 45678,
            "durationMs" to "5000.75",
            "content" to "123456",
        )
        assertEquals(
            listOf("123456", "1,234 个文件，45,678 处匹配，5,000.75 ms", "123456"),
            toolDetails(json("detail" to search)).map { it.text },
        )
    }
}
