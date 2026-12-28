package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.canListProviderOptions
import com.kevinzonda.paseo.core.protocol.controlQuery
import com.kevinzonda.paseo.core.protocol.withControlChoice
import com.kevinzonda.paseo.feature.composer.composerRequest
import com.kevinzonda.paseo.feature.composer.withSwitchSetting
import com.kevinzonda.paseo.feature.provider.addProfileToLaunch
import com.kevinzonda.paseo.feature.provider.withDraftProfile
import com.kevinzonda.paseo.feature.provider.withSetting
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class DraftProviderOptionsTest {
    private val capabilities = json(
        "providerOptionControls" to true, "providerSwitching" to true, "agentMessageQueue" to true,
    )
    private val info = json("features" to capabilities)
    private val target = json(
        "provider" to "acme", "model" to "large", "modeId" to "review", "thinkingOptionId" to "low",
    )
    private val options = json("speed" to "quick", "tools" to false)

    @Test fun resolveDraftOptionsOnTheDemoHost() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1" && System.getenv("PN_DEMO") == "1")
        runBlocking {
            val endpoint = parseEndpoint("127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864"))
            val client = Daemon(Host.create("test", endpoint), { _, _ -> })
            try {
                assertTrue(client.connect().canListProviderOptions())
                client.subscribeSession()
                val workspace = client.rpc("fetch_workspaces_request", json("subscribe" to Json()))
                    .rows("entries").first { it.cwd.contains("paseo-native-test-") }
                for (provider in listOf("codex", "claude")) {
                    val query = json("provider" to provider).controlQuery(workspace.cwd, Json())
                    val reply = client.rpc("provider.controls.list.request", query)
                    assertEquals(provider, reply.str("provider"))
                    assertNotNull(reply.optJSONArray("controls"))
                    assertNotNull(reply.optJSONObject("options"))
                }
            } finally {
                client.close()
            }
        }
    }

    @Test fun requiresControlsAndDaemonReadOrHubExecute() {
        assertFalse(Json().canListProviderOptions())
        assertTrue(info.canListProviderOptions())
        fun granted(vararg permissions: String) =
            info.withSetting("permissions", JSONArray(permissions.toList())).canListProviderOptions()
        assertFalse(granted())
        assertFalse(granted("workspace.write"))
        assertTrue(granted("daemon.read"))
        assertTrue(granted("hub.execute"))
    }

    @Test fun queryIncludesOnlyDraftInputsAndNeverTheMessage() {
        val staged = target.withSetting("systemPrompt", "private").put("attachments", JSONArray())
            .put("providerOptions", json("ignored" to true)).withControlChoice(target, options)
        val query = staged.controlQuery("/repo", options).getJSONObject("draftConfig")
        assertEquals(6, query.length())
        for (key in listOf("provider", "model", "modeId", "thinkingOptionId"))
            assertEquals(target.getString(key), query.getString(key))
        assertEquals("/repo", query.getString("cwd"))
        assertFalse(query.getJSONObject("providerOptions").getBoolean("tools"))
        assertFalse(staged.has("cwd"))
        val defaults = json("provider" to "acme", "model" to "").controlQuery("", Json()).obj("draftConfig")
        assertEquals(2, defaults.length())
        assertEquals("~", defaults.getString("cwd"))
    }

    @Test fun optionsSurviveDraftSerializationAndStayOnMatchingHostAndConfiguration() {
        val fields = json("provider" to "acme", "controlHost" to "home", "prompt" to "task")
            .withControlChoice(target, options)
        val restored = WorkspaceTab(TabKind.Draft, "id", draft = fields.toString()).fields()
        fun launch(config: Json = target, host: String = "home", server: Json = info) =
            Json(config.toString()).apply { addProfileToLaunch(restored, host, server) }
        val ready = launch()
        assertEquals("quick", ready.getJSONObject("providerOptions").getString("speed"))
        assertFalse(ready.has("controlEdits"))
        assertFalse(ready.has("prompt"))
        assertFalse(launch(host = "another").has("providerOptions"))
        assertFalse(launch(server = Json()).has("providerOptions"))
        for (field in listOf("provider", "model", "modeId", "thinkingOptionId"))
            assertFalse(launch(target.withSetting(field, "other")).has("providerOptions"))
        assertFalse(restored.withDraftProfile(null, "").has("controlEdits"))
    }

    @Test fun resetOverridesProfileWithoutLosingThePromptAndReapplyingRestoresOptions() {
        val profile = target.withSetting("systemPrompt", "be helpful").put("options", options)
        val inherited = Json().withDraftProfile(profile, "home")
        val reset = inherited.withControlChoice(target, Json()).put("controlHost", "home")
        val launch = Json(target.toString())
        launch.addProfileToLaunch(reset, "home", info)
        assertFalse(launch.has("providerOptions"))
        assertEquals("be helpful", launch.str("systemPrompt"))
        launch.addProfileToLaunch(reset.withDraftProfile(profile, "home"), "home", info)
        assertEquals("quick", launch.obj("providerOptions").str("speed"))
    }

    @Test fun queuedSwitchHasOnlyExplicitEditsForTheSelectedModelAndCanRestoreItsOriginalOptions() {
        val seed = json("provider" to "acme", "model" to "large",
            "providerOptions" to json("speed" to "normal"))
        val staged = seed.withControlChoice(seed, options)
        val other = staged.withSwitchSetting("model", "small")
        fun send(value: Json, features: Json = capabilities) = Json().apply {
            assertEquals("agent.provider.switch.request", composerRequest(this, features, "queue", value))
            assertFalse(has("controlEdits"))
            assertEquals("queue", getString("activeTurnBehavior"))
        }
        assertEquals("quick", send(staged).obj("providerOptions").str("speed"))
        assertEquals("normal", send(other).obj("providerOptions").str("speed"))
        assertEquals("quick", send(other.withSwitchSetting("model", "large")).obj("providerOptions").str("speed"))
        assertFalse(send(staged.withControlChoice(staged, Json())).has("providerOptions"))
        assertEquals("normal", send(staged, capabilities.withSetting("providerOptionControls", false))
            .obj("providerOptions").str("speed"))
    }
}
