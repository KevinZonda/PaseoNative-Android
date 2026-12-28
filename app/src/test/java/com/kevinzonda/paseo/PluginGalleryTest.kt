package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.feature.tools.filterPlugins
import com.kevinzonda.paseo.feature.tools.listingText
import com.kevinzonda.paseo.feature.tools.pluginJsonValue
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class PluginGalleryTest {
    @Test fun galleryMatchesLocalizedDescriptionsAndRegistryIds() {
        val p = Json("""{"id":"owner/tool","categories":["dev"],"author":{"github":"Alice"},
          "translations":{"zh":{"name":"工具"},"zh-CN":{"description":"项目搜索"}}}""")
        assertEquals("工具", p.listingText("name"))
        assertEquals(listOf(p), filterPlugins(listOf(p), " 搜索 ", "dev"))
        assertTrue(filterPlugins(listOf(p), "搜索", "other").isEmpty())
        assertEquals(listOf(p), filterPlugins(listOf(p), "alice"))
        val installed = Json("""{"installation":{"identity":{"registry":{"id":"owner/tool"}}}}""")
        assertEquals(p.id, installed.listingId)
        val op = installChange(p.id)
        assertEquals("plugin.source.install.request", op.type)
        assertEquals(p.id, op.fields.getString("source"))
    }

    @Test fun onlyAppliesMatchingProposalAndRejectsFailedResults() {
        val expected = Json("""{"identity":{"kind":"npm","packageName":"plugin","pluginPath":"."},
            "installationRoot":"/sandbox","revision":"1.0.0"}""")
        val target = Json("""{"kind":"npm","version":"2.0.0","resolved":"https://example.invalid","integrity":"test"}""")
        val proposal = json("id" to "demo", "expected" to expected, "target" to target)
        val preview = json("id" to "demo", "outcome" to "update", "proposal" to proposal)
        val op = pluginUpdate(preview)!!
        assertEquals("plugin.source.update.apply.request", op.type)
        assertSame(proposal, op.fields.rows("proposals").single())
        val row = json("id" to "demo", "outcome" to "error", "error" to "changed")
        val reply = json("plugins" to JSONArray().put(row))
        assertEquals("changed", assertThrows(IllegalStateException::class.java) { op.result(reply) }.message)
        row.put("outcome", "updated").put("plugin", json("id" to "demo"))
        assertTrue(op.result(reply).contains("demo"))
        assertNull(pluginUpdate(preview.put("id", "other")))
        assertNull(pluginUpdate(preview.put("id", "demo").put("outcome", "local")))
    }

    @Test fun settingsPreserveRevisionAndDoNotRetryConflicts() = runBlocking {
        val calls = mutableListOf<Json>()
        val api = PluginSettingsApi("test", "display") { type, request ->
            assertEquals("plugin.rpc.invoke.request", type)
            assertEquals("test", request.str("pluginId"))
            calls += request
            json("output" to when (request.str("method")) {
                "settings.display.read" -> json("status" to "ready", "values" to Json(), "revision" to "r1")
                "settings.display.write" -> json("status" to "conflict", "error" to "changed")
                "settings.display.reset" -> json("status" to "saved", "revision" to "r2", "values" to Json())
                else -> error("unexpected method")
            })
        }
        val state = api.read()
        val conflict = runCatching { api.write(state.str("revision"), pluginJsonValue("""{"title":"test"}""")) }
        assertTrue(conflict.exceptionOrNull()!!.message!!.contains("changed"))
        assertEquals("r1", calls.last().obj("input").str("revision"))
        assertEquals("test", calls.last().obj("input").obj("values").str("title"))
        assertEquals("r2", api.reset("r1").str("revision"))
        assertFalse(calls.last().obj("input").has("values"))
        assertEquals(3, calls.size)
    }

    @Test fun rejectsMalformedSettingsAndKeepsServerValidationErrors() = runBlocking {
        val output = json("status" to "ready", "revision" to Json.NULL, "values" to Json())
        val api = PluginSettingsApi("test", "display") { _, _ -> json("output" to output) }
        assertTrue(runCatching { api.read() }.isFailure)
        output.put("status", "invalid").put("revision", "r2").put("error", "Check title")
        assertEquals("invalid", api.read().str("status"))
        assertEquals("Check title", runCatching { api.write("r2", Json()) }.exceptionOrNull()?.message)
    }

    @Test fun rejectsMethodInjectionAndDisallowsManagementForReadOnlyHosts() {
        assertThrows(IllegalArgumentException::class.java) {
            PluginSettingsApi("demo", "foo.reset") { _, _ -> error("unexpected") }
        }
        assertThrows(IllegalArgumentException::class.java) { pluginJsonValue("{}[]") }
        val access = PluginAccess(Json("""{"permissions":["daemon.read"],"features":{"pluginRegistry":true}}"""))
        assertTrue(access.read)
        assertFalse(access.manage)
        assertTrue(access.supports("pluginRegistry"))
        assertFalse(access.supports("pluginSourceUpdates"))
    }
}
