package com.kevinzonda.paseo

import androidx.lifecycle.viewModelScope
import com.kevinzonda.paseo.core.storage.*
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.navigation.foregroundSpaces
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*

// A delayed directory save may replace another queued save until the disk worker
// claims it. Explicit flushes, cleanup and changes of owner are ordering barriers.
internal class DirectorySaves {
    private val pending = mutableMapOf<String, AtomicReference<Directory?>>()

    fun offer(uid: String, data: Directory): AtomicReference<Directory?>? {
        val slot = pending[uid]
        val queued = slot?.get()
        if (queued != null && slot.compareAndSet(queued, data)) return null
        return AtomicReference<Directory?>(data).also { pending[uid] = it }
    }

    fun seal(uid: String) {
        pending.remove(uid)
    }
}

internal class CacheCoordinator(private val model: PaseoModel, app: android.app.Application) {
    private val cache =
        OfflineStore(java.io.File(app.noBackupFilesDir, "offline-v1"), model.storage.cipher)
    private val cacheWrites = CoroutineScope(SupervisorJob() + cacheIO)
    private val directorySaves = DirectorySaves()
    private var background = false
    val recentChats = RecentChats()

    // A lifecycle change is a checkpoint. Never leave a pending background batch
    // delaying an update once the user has returned to the directory.
    fun setBackground(value: Boolean) {
        if (background == value) return
        background = value
        for (owner in model.connections) {
            if (owner.pendingDirectory != null) saveDirectory(owner)
        }
    }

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
        directorySaves.seal(uid)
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

    fun saveDirectory(owner: HostSession? = model.selected, batch: Boolean = false) {
        if (owner?.daemon == null) return
        val uid = owner.host.uid
        owner.pendingDirectory?.cancel()
        owner.pendingDirectory = null
        val data = Directory(owner.spaces, owner.agents)
        owner.directoryTime = data.time
        if (batch) {
            val slot = directorySaves.offer(uid, data) ?: return
            writeCache(uid) { cache.saveDirectory(uid, checkNotNull(slot.getAndSet(null))) }
        } else {
            directorySaves.seal(uid)
            writeCache(uid) { cache.saveDirectory(uid, data) }
        }
    }

    fun directoryChanged(owner: HostSession) {
        if (owner.daemon == null || owner.pendingDirectory != null || owner.refreshing) return
        owner.pendingDirectory = model.viewModelScope.launch {
            // Batch from the first change so even a continuous stream of status
            // updates is persisted. Explicit deletes and disconnects flush early.
            delay(if (background) 3_000L else 300L)
            owner.pendingDirectory = null
            saveDirectory(owner, batch = true)
        }
    }

    suspend fun readHistory(key: Conversation, includeSpot: Boolean): Pair<History?, ReadingSpot?> =
        withContext(cacheIO) {
            cache.loadHistory(key) to
                if (includeSpot) runCatching { cache.loadSpot(key) }.getOrNull() else null
        }

    fun storeHistory(key: Conversation, history: History, spot: ReadingSpot?) {
        directorySaves.seal(key.host)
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
        directorySaves.seal(uid)
        recentChats.forget(uid)
        model.explorer.clearSnapshots(uid)
        model.rich.cache.invalidate()
        model.rich.imageDecoder.clear()
        model.rich.missingImages.clear(uid)
        if (model.rich.viewer?.route?.host == uid) model.rich.closeViewer()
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
