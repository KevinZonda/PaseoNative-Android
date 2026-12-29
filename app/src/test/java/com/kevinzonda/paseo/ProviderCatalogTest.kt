package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.ProviderCatalog
import com.kevinzonda.paseo.design.I
import com.kevinzonda.paseo.feature.composer.ComposerModel
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class ProviderCatalogTest {
    private val catalog = ProviderCatalog()

    private fun compact(hash: String = "h", index: Int = 0) = Json(
        """{
            "entries": [], "snapshotHash": "$hash", "fetchedAt": {"codex":"first"},
            "compactSnapshot": {
                "entries": [
                    {"provider":"codex","modes":[{"id":"safe","icon":"ShieldPlus"}],
                     "models":[{"id":"a","thinkingSet":$index},{"id":"b","thinkingSet":0},
                               {"id":"c","defaultThinkingOptionId":"inline"}]},
                    {"provider":"unavailable","status":"missing"}
                ],
                "thinkingSets":[{"options":[{"id":"high"}],"defaultOptionId":"high"}]
            }
        }"""
    )

    @Test fun expandsThinkingSetsAndResolvesIconsForRuntimeModes() {
        val result = catalog.prepare(Json()).decode(compact())
        val entries = result.rows("entries")
        assertEquals("missing", entries.last().str("status"))
        assertEquals("first", entries.first().str("fetchedAt"))
        val models = entries.first().rows("models")
        for (model in models.take(2)) {
            assertEquals("codex", model.str("provider"))
            assertEquals("high", model.rows("thinkingOptions").single().id)
            assertEquals("high", model.str("defaultThinkingOptionId"))
            assertFalse(model.has("thinkingSet"))
        }
        assertEquals("inline", models.last().str("defaultThinkingOptionId"))
        assertFalse(models.last().has("thinkingOptions"))
        val runtime = Json("""{"availableModes":[{"id":"safe"}]}""")
        val config = ComposerModel(runtime, entries.first())
        assertSame(I.ShieldPlus, config.modeIcon(config.modes.single()))
        assertSame(I.ShieldOff, config.modeIcon(json("icon" to "shield-off")))
        assertSame(I.SmartToy, config.modeIcon(json("icon" to "PluginSpecificIcon")))
    }

    @Test fun permissionIconsPreferRuntimeThenCatalogBeforeModeFallbacks() {
        val provider = Json("""{"modes":[{"id":"full-access","icon":"ShieldOff"}]}""")
        val live = ComposerModel(Json(), provider)
        assertSame(I.ShieldOff, live.modeIcon(json("id" to "full-access")))
        assertSame(I.ShieldPlus, live.modeIcon(json("id" to "full-access", "icon" to "ShieldPlus")))
        val bare = ComposerModel(Json(), null)
        assertSame(I.ShieldAlert, bare.modeIcon(json("id" to "full-access")))
        assertSame(I.ShieldAlert, bare.modeIcon(json("isUnattended" to true)))
        assertSame(I.Visibility, bare.modeIcon(json("id" to "read-only")))
        assertSame(I.ShieldQuestion, bare.modeIcon(json("id" to "on-request")))
    }

    @Test fun reusesContentAcrossDirectoriesAndKeepsFreshnessSeparate() {
        val first = json("cwd" to "/a")
        val initial = catalog.prepare(first).decode(compact()).rows("entries").first()
        assertFalse(first.has("knownHashes"))
        initial.rows("models").first().put("id", "edited")

        val second = json("cwd" to "/b")
        val request = catalog.prepare(second)
        assertFalse(second.has("ifNoneMatch"))
        assertEquals(listOf("h"), second.values("knownHashes"))
        val response = Json("""{"snapshotHash":"h","entries":[],"notModified":true,"fetchedAt":{"codex":"new"}}""")
        val entry = request.decode(response).rows("entries").first()
        assertEquals("new", entry.str("fetchedAt"))
        assertEquals("a", entry.rows("models").first().id)
        assertEquals("first", initial.str("fetchedAt"))

        val push = catalog.prepare(second)
        assertEquals("h", second.str("ifNoneMatch"))
        val reference = Json("""{"snapshotHash":"h","entries":[],"fetchedAt":{}}""")
        assertFalse(push.decode(reference).rows("entries").first().has("fetchedAt"))
        assertNull(push.decodeIfAvailable(json("snapshotHash" to "newHash")))
        ProviderCatalog().prepare(second)
        assertFalse(second.has("knownHashes"))
        assertFalse(second.has("ifNoneMatch"))
    }

    @Test fun inFlightReferencesSurviveEvictionAndInvalidBodiesAreNeverAdvertised() {
        assertThrows(IOException::class.java) { catalog.prepare(Json()).decode(compact("bad", 2)) }
        val fields = Json()
        catalog.prepare(fields).decode(compact())
        assertFalse(fields.has("knownHashes"))
        val pending = catalog.prepare(Json())
        repeat(12) { catalog.prepare(Json()).decode(compact("later$it")) }
        val next = catalog.prepare(fields)
        assertFalse("h" in fields.values("knownHashes"))
        val reference = json("notModified" to true, "snapshotHash" to "h")
        assertThrows(IOException::class.java) { next.decode(reference) }
        assertEquals(2, pending.decode(reference).rows("entries").size)
    }

    @Test fun acceptsLegacyEntriesAndCompactBodiesWithEmbeddedFreshness() {
        val legacy = Json("""{"entries":[{"provider":"codex","fetchedAt":"old"}]}""")
        assertSame(legacy, catalog.prepare(Json()).decode(legacy))
        val embedded = compact()
        embedded.remove("fetchedAt")
        embedded.obj("compactSnapshot").rows("entries").first().put("fetchedAt", "embedded")
        assertEquals("embedded", catalog.prepare(Json()).decode(embedded).rows("entries").first().str("fetchedAt"))
    }
}
