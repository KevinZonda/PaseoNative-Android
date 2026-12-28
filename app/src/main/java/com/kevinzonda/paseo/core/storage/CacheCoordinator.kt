package com.kevinzonda.paseo.core.storage

import androidx.lifecycle.viewModelScope
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.feature.chat.History
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.foregroundSpaces
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*

internal class CacheCoordinator(private val model: PaseoModel, app: android.app.Application) {
    private val cache =
        OfflineStore(java.io.File(app.noBackupFilesDir, "offline-v1"), model.storage.cipher)
    private val cacheWrites = CoroutineScope(SupervisorJob() + cacheIO)
    val recentChats = RecentChats()
    // Reads, snapshots, eviction and removals are serialized across host switches. Never let
    // a callback from a previous connection repaint an unrelated directory.
    private fun writeCache(host: String, operation: () -> Set<String>?) {
        val owner = model.pool[host] ?: return
        val token = owner.cacheGeneration
        cacheWrites.launch {
            val outcome = runCatching { operation() }
            withContext(Dispatchers.Main.immediate) {
                if (owner.cacheGeneration != token || owner !== model.pool[host]) return@withContext
                outcome
                    .onSuccess { ids -> if (ids != null) owner.cachedIds = ids }
                    .onFailure { owner.cacheError = true }
            }
        }
    }

    suspend fun restoreDirectory(owner: HostSession) {
        val uid = owner.host.uid
        val token = owner.cacheGeneration
        val result = runCatching {
            withContext(cacheIO) {
                val data = cache.loadDirectory(uid) ?: return@withContext null
                data to cache.cached(uid, data.agents)
            }
        }
        currentCoroutineContext().ensureActive()
        if (token != owner.cacheGeneration || model.pool[uid] !== owner || owner.daemon != null) return
        val (data, ids) = result.onFailure { owner.cacheError = true }.getOrNull() ?: return
        owner.spaces = data.work
        owner.agents = data.agents
        owner.cachedIds = ids
        owner.directoryTime = data.time
        if (owner === model.selected) {
            model.workspaceId = model.spaces.foregroundSpaces().firstOrNull()?.id.orEmpty()
            model.tabs.reconcile(false)
        }
    }

    fun saveDirectory(owner: HostSession? = model.selected) {
        if (owner?.daemon == null) return
        val uid = owner.host.uid
        owner.pendingDirectory?.cancel()
        owner.pendingDirectory = null
        val data = Directory(owner.spaces, owner.agents)
        owner.directoryTime = data.time
        writeCache(uid) { cache.saveDirectory(uid, data) }
    }

    fun directoryChanged(owner: HostSession) {
        if (owner.daemon == null || owner.pendingDirectory != null || owner.refreshing) return
        owner.pendingDirectory = model.viewModelScope.launch {
            delay(300)
            owner.pendingDirectory = null
            saveDirectory(owner)
        }
    }

    suspend fun readHistory(key: Conversation, includeSpot: Boolean): Pair<History?, ReadingSpot?> =
        withContext(cacheIO) {
            cache.loadHistory(key) to
                if (includeSpot) runCatching { cache.loadSpot(key) }.getOrNull() else null
        }

    fun storeHistory(key: Conversation, history: History, spot: ReadingSpot?) {
        recentChats.save(key, history, spot)
        val list = model.agents
        writeCache(key.host) {
            cache.saveHistory(key, history)
            cache.cached(key.host, list)
        }
    }

    fun storeSpot(key: Conversation, spot: ReadingSpot?) {
        recentChats.position(key, spot)
        writeCache(key.host) {
            cache.saveSpot(key, spot)
            null
        }
    }

    fun purge(uid: String) {
        recentChats.forget(uid)
        model.explorer.clearSnapshots(uid)
        model.rich.cache.invalidate()
        model.rich.missingImages.clear(uid)
        if (model.rich.link?.uid == uid) model.rich.link = null
        cacheWrites.launch {
            val filesCleared = runCatching { model.rich.cache.clear(uid) }.isSuccess
            val success = runCatching { cache.clear(uid) }.isSuccess && filesCleared
            withContext(Dispatchers.Main.immediate) {
                if (!success) model.error = ui("无法清除缓存，请检查设备存储")
            }
        }
    }

    private companion object {
        val cacheIO = Dispatchers.IO.limitedParallelism(1)
    }
}
