package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.ui
import java.io.IOException
import org.json.JSONArray

/** Per connection. The same content can be reused across directories, with new freshness data. */
internal class ProviderCatalog {
    private val bodies = linkedMapOf<String, String>()
    private val lastHash = linkedMapOf<String, String>()

    @Synchronized
    fun prepare(fields: Json): Request {
        val cwd = fields.str("cwd")
        fields.remove("knownHashes")
        fields.remove("ifNoneMatch")
        if (bodies.isNotEmpty()) fields.put("knownHashes", JSONArray(bodies.keys))
        lastHash[cwd]?.takeIf { it in bodies }?.let { fields.put("ifNoneMatch", it) }
        // A concurrent request can evict a body after we've advertised its hash.
        return Request(cwd, bodies.toMap())
    }

    @Synchronized
    private fun remember(cwd: String, hash: String, body: String) {
        bodies.remove(hash)
        bodies[hash] = body
        if (bodies.size > 8) bodies.remove(bodies.keys.first())
        lastHash.remove(cwd)
        lastHash[cwd] = hash
        if (lastHash.size > 32) lastHash.remove(lastHash.keys.first())
    }

    inner class Request(private val cwd: String, private val known: Map<String, String>) {
        fun decode(payload: Json): Json =
            decodeIfAvailable(payload) ?: throw IOException(ui("主机返回了未知的提供方快照引用"))

        fun decodeIfAvailable(payload: Json): Json? {
            val hash = payload.str("snapshotHash")
            val compact = payload.optJSONObject("compactSnapshot")
            val body = when {
                compact != null -> compact.toString()
                payload.optBoolean("notModified") -> known[hash] ?: return null
                hash.isEmpty() || payload.rows("entries").isNotEmpty() -> return payload
                else -> known[hash] ?: return null
            }
            val snapshot = compact ?: Json(body)
            val entries = snapshot.getJSONArray("entries")
            val sets = snapshot.getJSONArray("thinkingSets")
            val freshness = payload.optJSONObject("fetchedAt")
            for (index in 0 until entries.length()) {
                val entry = entries.getJSONObject(index)
                val provider = entry.getString("provider")
                if (freshness != null) entry.put("fetchedAt", freshness.opt(provider))
                for (model in entry.rows("models")) {
                    model.put("provider", provider)
                    if (!model.has("thinkingSet")) continue
                    val key = model.remove("thinkingSet") as? Int
                    val set = key?.let { sets.optJSONObject(it) }
                        ?: throw IOException(ui("模型引用了无效的思考选项"))
                    model.put("thinkingOptions", set.getJSONArray("options"))
                    if (!set.isNull("defaultOptionId"))
                        model.put("defaultThinkingOptionId", set.getString("defaultOptionId"))
                }
            }
            if (hash.isNotEmpty()) remember(cwd, hash, body)
            payload.remove("compactSnapshot")
            return payload.put("entries", entries)
        }
    }
}
