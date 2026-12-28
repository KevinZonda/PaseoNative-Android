package com.kevinzonda.paseo.feature.provider

import com.kevinzonda.paseo.Page
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.providerSnapshot
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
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

/** Only the selected directory owns the composer's provider list. Called on the model thread. */
internal class ActiveProviderCatalog {
    private var cwd: String? = null
    private var resolved: String? = null
    private var running: Job? = null
    private var pending: Json? = null

    fun load(m: PaseoModel, directory: String?, force: Boolean = false): Job {
        running?.cancel()
        pending = null
        cwd = directory ?: m.agent?.cwd?.takeIf { m.page == Page.Chat }
        resolved = null
        return refresh(m, force)
    }

    fun update(m: PaseoModel, payload: Json) {
        val directory = payload.str("cwd")
        if (directory != cwd.orEmpty() && directory != resolved) return
        pending = payload
        if (running?.isActive != true) refresh(m)
    }

    private fun refresh(m: PaseoModel, force: Boolean = false): Job = m.act {
        val client = m.client()
        if (force && ProviderAccess(m.info).refresh) {
            client.refreshProviderSnapshot(cwd)
            if (client !== m.daemon) return@act
            pending = null
        }
        val fields = json("cwd" to cwd)
        do {
            val announcement = pending
            pending = null
            val local = announcement?.let {
                withContext(Dispatchers.Default) {
                    client.providerCatalog.prepare(fields).decodeIfAvailable(it)
                }
            }
            val snapshot = local ?: client.providerSnapshot(cwd)
            if (client !== m.daemon) return@act
            resolved = snapshot.str("cwd", cwd.orEmpty())
            // Coalesce pushes received during a fetch. Only publish the newest result.
            if (pending == null) m.providers = snapshot.rows("entries")
        } while (pending != null)
    }.also { running = it }
}
