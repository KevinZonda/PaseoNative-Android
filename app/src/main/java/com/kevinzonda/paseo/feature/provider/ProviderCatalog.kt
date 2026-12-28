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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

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
