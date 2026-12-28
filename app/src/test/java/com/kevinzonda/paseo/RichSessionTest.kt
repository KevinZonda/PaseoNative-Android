package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.RICH_MAX_BYTES
import com.kevinzonda.paseo.core.storage.History
import com.kevinzonda.paseo.feature.chat.Timeline
import com.kevinzonda.paseo.feature.chat.streamRows
import com.kevinzonda.paseo.feature.media.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Exercise the same parser and destination routing as Chat after restoring a daemon timeline. */
class RichSessionTest {
    @Test
    fun restoredMarkdownStillReadsTheCorrectHostFiles() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1" && System.getenv("PN_RICH") == "1")
        val port = System.getenv("PN_PORT") ?: "7864"
        val daemon = Daemon(Host.create("test", parseEndpoint("127.0.0.1:$port")), { _, _ -> })
        try {
            runBlocking {
                daemon.connect()
                daemon.subscribeSession()
                val agents = daemon.rpc(
                    "fetch_agents_request",
                    json("scope" to "active", "subscribe" to Json()),
                ).rows("entries").map { it.obj("agent") }

                suspend fun restored(title: String): List<MdBlock> {
                    val agent = agents.single { it.title == title }
                    check(agent.cwd.contains("paseo-native-test-"))
                    val page = daemon.rpc(
                        "fetch_agent_timeline_request",
                        json("agentId" to agent.id, "direction" to "tail", "limit" to 30),
                    )
                    val live = Timeline()
                    assertTrue(live.replace(page))
                    val history = History.decode(Json(live.history()!!.encode().toString()))
                    val replay = Timeline().apply { restore(history) }
                    val assistant = streamRows(replay.snapshot()).single { it.type == "assistant_message" }
                    val source = assistant.entries.single().text
                    assertEquals(live.snapshot().last { it.type == "assistant_message" }.text, source)
                    return RichMarkdownParser().update(source, false).blocks
                }

                val cwd = agents.single { it.title == "本地图片与媒体" }.cwd
                fun pieces(blocks: List<MdBlock>) =
                    blocks.filterIsInstance<MdBlock.Body>().flatMap { mdPieces(it.runs, cwd) }
                val previews = pieces(restored("本地图片与媒体")).filterIsInstance<MdPiece.Preview>()
                assertEquals(
                    listOf(RichKind.IMAGE, RichKind.VIDEO, RichKind.AUDIO, RichKind.PDF),
                    previews.map { it.target.kind },
                )
                for (preview in previews) {
                    assertFalse(preview.target.outside || preview.target.external)
                    val (directory, path) = richHostPath(cwd, preview.target)
                    val bytes = daemon.richTransfers.read(directory, path, RICH_MAX_BYTES).bytes
                    when (preview.target.kind) {
                        RichKind.IMAGE -> assertEquals("PNG", bytes.decodeToString(1, 4))
                        RichKind.PDF -> assertEquals("%PDF", bytes.decodeToString(0, 4))
                        else -> assertEquals("ftyp", bytes.decodeToString(4, 8))
                    }
                }
                val code = restored("代码与文件定位")
                assertEquals(listOf("kotlin", "diff"), code.filterIsInstance<MdBlock.Fence>().map { it.language })
                val range = pieces(code).filterIsInstance<MdPiece.Line>()
                    .flatMap { it.parts }.mapNotNull { it.second }.single { it.lineStart != null }
                assertEquals(6, range.lineStart)
                assertEquals(9, range.lineEnd)
                val (directory, path) = richHostPath(cwd, range)
                val file = daemon.richTransfers.read(directory, path, 4096)
                assertTrue(file.bytes.decodeToString().lines()[5].contains("fun lift"))
                assertEquals(1, restored("对比交互方案").count { it is MdBlock.Table })
                assertEquals(2, pieces(restored("公式与计算")).count { it is MdPiece.Formula })
                assertEquals(2, restored("流程图与静态内容").count { it is MdBlock.Fence })
                val long = restored("长消息与未闭合代码")
                assertTrue(long.size > 100)
                assertTrue((long.last() as MdBlock.Fence).code.contains("val clipped"))
            }
        } finally {
            daemon.close()
        }
    }
}
