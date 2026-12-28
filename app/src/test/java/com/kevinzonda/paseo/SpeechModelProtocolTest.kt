package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.SpeechModelCatalog
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SpeechModelProtocolTest {
    private fun model(status: String, inUse: Boolean = false) = json(
        "id" to "sense-voice", "kind" to "stt", "label" to "SenseVoice",
        "description" to "Test", "languages" to JSONArray(listOf("zh", "en")),
        "downloadSizeBytes" to 3_000_000_000L, "isDefault" to true, "inUse" to inUse,
        "status" to status,
    )

    private fun response(vararg entries: Json) = json("models" to JSONArray(entries.toList()))

    @Test fun handlesProgressWithUnknownTotalAndOnlyPollsDuringInstallation() = runBlocking {
        var entry = model("downloading").put("receivedBytes", 19L)
        val catalog = SpeechModelCatalog({ json() }) { type, fields ->
            assertEquals("speech.local_models.list.request", type)
            assertEquals(0, fields.length())
            response(entry)
        }
        val first = catalog.list().single()
        assertEquals(3_000_000_000L, first.downloadSizeBytes)
        assertEquals(listOf("zh", "en"), first.languages)
        assertTrue(first.busy)
        assertNull(first.action)
        assertNull(first.percent)
        entry.put("totalBytes", 60)
        assertEquals(31, catalog.list().single().percent)
        entry.put("receivedBytes", 61)
        assertEquals(100, catalog.list().single().percent)
        entry = model("extracting")
        assertTrue(catalog.list().single().busy)
        assertNull(catalog.list().single().action)
        entry = model("installed", inUse = true)
        assertFalse(catalog.list().single().busy)
        assertNull(catalog.list().single().action)
        entry = model("future_state")
        assertNull(catalog.list().single().action)
    }

    @Test fun downloadRetryAndDeleteOnlySendTheHostModelId() = runBlocking {
        var entry = model("not_installed")
        val writes = mutableListOf<String>()
        val catalog = SpeechModelCatalog({ json() }) { type, fields ->
            if (type == "speech.local_models.list.request") response(entry) else {
                assertEquals(1, fields.length())
                assertEquals("sense-voice", fields.getString("modelId"))
                writes.add(type)
                json()
            }
        }
        catalog.change(catalog.list().single())
        entry = model("failed").put("error", "Disk full")
        val failed = catalog.list().single()
        assertFalse(failed.busy)
        assertEquals("Disk full", failed.error)
        catalog.change(failed)
        entry = model("installed")
        catalog.change(catalog.list().single())
        assertEquals(listOf(
            "speech.local_models.download.request", "speech.local_models.download.request",
            "speech.local_models.delete.request",
        ), writes)
    }

    @Test fun checksPermissionsBeforeReadingAndAgainAfterRevalidation() = runBlocking {
        val readOnly = json("permissions" to JSONArray(listOf("daemon.read")))
        var access = json("permissions" to JSONArray(listOf("daemon.manage")))
        var calls = 0
        val catalog = SpeechModelCatalog({ access }) { _, _ ->
            calls++
            access = readOnly
            response(model("installed"))
        }
        assertTrue(runCatching { catalog.list() }.isFailure)
        assertEquals(0, calls)
        access = readOnly
        val item = catalog.list().single()
        assertTrue(runCatching { catalog.change(item) }.isFailure)
        assertEquals(1, calls)
        access = json("permissions" to JSONArray(listOf("daemon.read", "daemon.manage")))
        assertTrue(runCatching { catalog.change(item) }.isFailure)
        assertEquals(2, calls)
    }

    @Test fun rejectsStaleAmbiguousAndInUseModels() = runBlocking {
        var reply = response(model("installed"))
        val catalog = SpeechModelCatalog({ json() }) { type, _ ->
            assertEquals("speech.local_models.list.request", type)
            reply
        }
        val confirmed = catalog.list().single()
        reply = response(model("installed", inUse = true))
        assertTrue(runCatching { catalog.change(confirmed) }.isFailure)
        assertTrue(runCatching { catalog.change(catalog.list().single()) }.isFailure)
        reply = response(model("not_installed"))
        assertTrue(runCatching { catalog.change(confirmed) }.isFailure)
        reply = response(model("installed"), model("installed"))
        assertTrue(runCatching { catalog.list() }.isFailure)
        reply = response(model("installed").apply { remove("inUse") })
        assertTrue(runCatching { catalog.list() }.isFailure)
    }
}
