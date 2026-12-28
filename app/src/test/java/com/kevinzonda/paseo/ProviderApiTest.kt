package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.protocol.checkedProviderControls
import com.kevinzonda.paseo.core.protocol.controlQuery
import com.kevinzonda.paseo.feature.provider.profileLaunch
import com.kevinzonda.paseo.feature.provider.profileOptions
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ProviderApiTest {
    @Test fun providerControlsRequireBothTheRequestedProviderAndAnArray() {
        val reply = json("provider" to "a", "controls" to JSONArray())
        assertSame(reply, reply.checkedProviderControls("a"))
        assertThrows(IllegalStateException::class.java) { reply.checkedProviderControls("b") }
        assertThrows(IllegalStateException::class.java) {
            reply.put("controls", Json()).checkedProviderControls("a")
        }
    }

    @Test fun profileControlLookupNeverIncludesTheSystemPromptOrName() {
        val profile = json("provider" to "example", "model" to "one", "systemPrompt" to "private",
            "name" to "label", "options" to json("fast" to true))
        val config = profile.profileLaunch().controlQuery("~", profile.profileOptions()).getJSONObject("draftConfig")
        assertEquals(setOf("provider", "model", "cwd", "providerOptions"), config.keys().asSequence().toSet())
        assertTrue(config.obj("providerOptions").getBoolean("fast"))
    }
}
