package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.terminalCreationFields
import com.kevinzonda.paseo.core.protocol.terminalKeys
import com.kevinzonda.paseo.core.protocol.terminalPaletteClaim
import com.kevinzonda.paseo.core.protocol.terminalResize
import com.kevinzonda.paseo.feature.terminal.terminalDefaultColors
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TerminalApiTest {
    private val workspace = json("id" to "ws", "workspaceDirectory" to "/checkout", "cwd" to "/other")

    @Test fun legacyHostGetsOnlyWorkspaceAndDirectory() {
        val fields = terminalCreationFields(workspace, Json(), null)
        assertEquals(setOf("workspaceId", "cwd"), fields.keys().asSequence().toSet())
        assertEquals("ws", fields.str("workspaceId"))
        assertEquals("/checkout", fields.str("cwd"))
        assertNull(Json().terminalPaletteClaim())
    }

    @Test fun profileAndCreationOptionsFollowIndividualHostCapabilities() {
        val features = json("terminalCreateWithId" to true)
        val info = json("features" to features)
        val profile = json("name" to "Shell", "command" to "sh", "args" to JSONArray().put("-l"))
        val first = terminalCreationFields(workspace, info, profile)
        assertTrue(first.str("terminalId").isNotBlank())
        assertNotEquals(first.str("terminalId"), terminalCreationFields(workspace, info, profile).str("terminalId"))
        assertEquals("Shell", first.str("name"))
        assertEquals("sh", first.str("command"))
        assertEquals(listOf("-l"), first.values("args"))
        assertFalse(first.has("defaultColors"))

        features.remove("terminalCreateWithId")
        features.put("terminal-palette-ownership", true)
        val second = terminalCreationFields(workspace, info, null)
        assertFalse(second.has("terminalId"))
        val claim = checkNotNull(info.terminalPaletteClaim())
        assertEquals("claim", claim.str("intent"))
        assertEquals("palette", claim.str("type"))
        for (color in listOf("background", "foreground", "cursor")) {
            val expected = terminalDefaultColors().getString(color)
            assertEquals(expected, second.obj("defaultColors").getString(color))
            assertEquals(expected, claim.obj("defaultColors").getString(color))
        }
    }

    @Test fun rendererCommandsPreserveControlKeysAndResizeIntent() {
        val key = terminalKeys("\u0003")
        assertEquals("input", key.str("type"))
        assertEquals("\u0003", key.str("data"))
        val size = terminalResize(120, 40, claim = true)
        assertEquals("resize", size.str("type"))
        assertEquals("claim", size.str("intent"))
        assertEquals(120, size.getInt("cols"))
        assertEquals(40, size.getInt("rows"))
        assertEquals("update", terminalResize(80, 25, claim = false).str("intent"))
    }
}
