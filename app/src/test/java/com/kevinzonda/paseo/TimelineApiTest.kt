package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.TimelinePage
import org.junit.Assert.*
import org.junit.Test

class TimelineApiTest {
    @Test fun tailHasNoCursorAndUsesTheProjectedView() {
        val fields = TimelinePage.Tail.fields("agent", null)
        assertEquals("agent", fields.getString("agentId"))
        assertEquals("tail", fields.getString("direction"))
        assertEquals(80, fields.getInt("limit"))
        assertEquals("projected", fields.getString("projection"))
        assertFalse(fields.has("cursor"))
    }

    @Test fun historyAndCatchUpKeepTheEpochAndTheirOwnPageSizes() {
        val cursor = json("epoch" to "generation", "seq" to 47L)
        for ((page, direction, size) in listOf(
            Triple(TimelinePage.Before, "before", 60),
            Triple(TimelinePage.After, "after", 100),
        )) {
            val fields = page.fields("agent", cursor)
            assertEquals(direction, fields.getString("direction"))
            assertEquals(size, fields.getInt("limit"))
            assertEquals("projected", fields.getString("projection"))
            assertEquals("generation", fields.getJSONObject("cursor").getString("epoch"))
            assertEquals(47L, fields.getJSONObject("cursor").getLong("seq"))
        }
    }
}
