package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.storage.*
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DirectoryDeltaTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val cipher = DeviceCipher { key }
    private fun store() = OfflineStore(tmp.root, cipher)
    private val host = "test"
    private fun agent(id: String, title: String = id, workspace: String = "one") =
        json("id" to id, "title" to title, "workspaceId" to workspace, "secret" to "not-for-disk")
    private val original = Directory(
        listOf(json("id" to "one"), json("id" to "two")), List(300) { agent("chat$it") }, 1,
    )
    private fun file(name: String) = tmp.root.walk().single { it.name == name }

    @Test fun coldRestoreCombinesOnlyTheLatestUpdateWithItsCheckpoint() {
        val disk = store()
        disk.saveDirectory(host, original)
        val index = file("index").readBytes()
        val first = original.agents.toMutableList().apply {
            removeAt(75)
            add(0, agent("chat75", "private title"))
        }
        disk.saveDirectory(host, original.copy(agents = first, time = 2))
        val work = listOf(json("id" to "two", "title" to "renamed", "token" to "secret"), original.work.first())
        val next = first.toMutableList().apply { add(1, removeAt(299)) }
        disk.saveDirectory(host, Directory(work, next, 3))
        assertArrayEquals(index, file("index").readBytes())
        val update = file("updates").readBytes()
        assertTrue(update.size < index.size)
        assertFalse(update.decodeToString().contains("private title"))
        val saved = store().loadDirectory(host)!!
        assertEquals(3L, saved.time)
        assertEquals(next.map { it.id }, saved.agents.map { it.id })
        assertEquals("private title", saved.agents.first().title)
        assertFalse(saved.agents.any { it.has("secret") })
        assertEquals("renamed", saved.work.first().title)
        assertFalse(saved.work.first().has("token"))

        // Simulate stopping between replacing the checkpoint and deleting its old update.
        disk.saveDirectory(host, original.copy(agents = original.agents.drop(1), time = 4))
        file("index").resolveSibling("updates").writeBytes(update)
        assertEquals(4L, store().loadDirectory(host)!!.time)
        disk.clear(host)
        assertNull(store().loadDirectory(host))
    }

    @Test fun changingChatOwnershipPrunesHistoryAndSwitchingWritersForcesACheckpoint() {
        val disk = store()
        val chat = Conversation(host, "one", "chat0")
        disk.saveDirectory(host, original)
        disk.saveHistory(chat, History("epoch", 1, 1, null, emptyList()))
        disk.saveSpot(chat, ReadingSpot("x", 1))
        assertEquals(setOf("chat0"), disk.saveDirectory(host, original.copy(time = 2)))
        val moved = original.copy(agents = listOf(agent("chat0", workspace = "two")) + original.agents.drop(1))
        assertTrue(disk.saveDirectory(host, moved).isEmpty())
        assertNull(disk.loadHistory(chat))
        assertNull(disk.loadSpot(chat))
        // A late save made via another model cannot resurrect the moved chat.
        store().saveHistory(chat, History("epoch", 1, 1, null, emptyList()))
        disk.saveDirectory(host, moved.copy(time = 3))
        assertNull(disk.loadHistory(chat))
        assertEquals(3L, store().loadDirectory(host)!!.time)
        store().saveDirectory(host, original.copy(agents = emptyList()))
        disk.saveDirectory(host, moved.copy(time = 5))
        val latest = store().loadDirectory(host)!!
        assertEquals(300, latest.agents.size)
        assertEquals("two", latest.agents.first().getString("workspaceId"))
        assertEquals(5L, latest.time)
    }

    @Test fun aFailedUpdateDoesNotDamageThePreviousCommitAndOldIndexesStillLoad() {
        var fail = false
        val disk = OfflineStore(tmp.root, DeviceCipher { check(!fail); key })
        disk.saveDirectory(host, original)
        disk.saveDirectory(host, original.copy(time = 2))
        fail = true
        assertThrows(IllegalStateException::class.java) { disk.saveDirectory(host, original.copy(time = 3)) }
        assertEquals(2L, store().loadDirectory(host)!!.time)
        val index = file("index")
        val legacy = """{"work":[],"agents":[{"id":"old"}],"time":77}"""
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(legacy.toByteArray()) }
        val folder = checkNotNull(index.parentFile).name
        index.writeBytes(cipher.encrypt("offline/1/$folder/index", bytes.toByteArray()))
        assertEquals("old", store().loadDirectory(host)!!.agents.single().id)
    }

    @Test fun largeChangesCompactAndPendingSavesStopCoalescingAtBarriers() {
        val delta = DirectoryDelta("base", original)
        assertNull(delta.encode(original.copy(agents = List(300) { agent("chat$it", "new$it") })))
        val queue = DirectorySaves()
        val first = queue.offer(host, original)!!
        assertNull(queue.offer(host, original.copy(time = 2)))
        assertEquals(2L, first.getAndSet(null)!!.time)
        val next = queue.offer(host, original.copy(time = 3))!!
        queue.seal(host)
        val last = queue.offer(host, original.copy(time = 4))!!
        assertEquals(3L, next.get()!!.time)
        assertEquals(4L, last.get()!!.time)
    }
}
