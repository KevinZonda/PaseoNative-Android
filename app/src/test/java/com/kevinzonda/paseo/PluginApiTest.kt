package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.PluginAction
import com.kevinzonda.paseo.core.protocol.PluginInvocation
import com.kevinzonda.paseo.core.protocol.pluginSwitchChange
import org.junit.Assert.*
import org.junit.Test

class PluginApiTest {
    @Test fun pluginOperationUsesOnlyTheReviewedPluginIdAndRequiredFlag() {
        val plugin = json("id" to "example", "required" to true, "path" to "private")
        val toggle = PluginAction.Required.change(plugin, "change", "")
        assertEquals("plugin.set_required.request", toggle.type)
        assertFalse(toggle.fields.getBoolean("required"))
        assertEquals("example", toggle.fields.getString("pluginId"))
        assertEquals(2, toggle.fields.length())
        val reload = PluginAction.Reload.change(plugin, "reload", "")
        assertEquals("plugin.reload.request", reload.type)
        assertEquals(1, reload.fields.length())
        assertFalse(reload.installs)
    }

    @Test fun pluginCallsPreserveBinaryInputAndAllocateIndependentEnvelopes() {
        val input = byteArrayOf(0, 1, -1)
        val call = PluginInvocation("example", "method", input)
        val fields = call.fields()
        assertSame(input, fields.get("input"))
        fields.put("requestId", "first")
        assertFalse(call.fields().has("requestId"))
    }

    @Test fun enablingPluginsRequiresMatchingServerConfirmation() {
        val change = pluginSwitchChange(true)
        assertTrue(change.fields.getJSONObject("config").getBoolean("pluginsEnabled"))
        assertThrows(IllegalStateException::class.java) {
            change.result(json("config" to json("pluginsEnabled" to false)))
        }
    }
}
