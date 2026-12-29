package com.kevinzonda.paseo

import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.core.storage.History
import com.kevinzonda.paseo.feature.chat.LocalBenchmarkTranscript
import com.kevinzonda.paseo.feature.host.HostSession

// Only installed with the profileable benchmark APK. Use the normal cached-chat
// route, including the real sidebar, composer, Markdown renderer and glass.
class BenchmarkActivity : ComponentActivity() {
    private val model by viewModels<PaseoModel>()
    private var recorder: FrameRecorder? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        recorder?.touch(event)
        return super.dispatchTouchEvent(event)
    }

    override fun onDestroy() {
        recorder?.close()
        super.onDestroy()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (intent.getBooleanExtra("recordFrames", false)) recorder = FrameRecorder(window)
        model.glass = intent.getIntExtra("glass", 0).coerceIn(0, 2)
        model.theme = 1
        if (model.agentId.isEmpty()) model.openSample()
        setContent {
            var ready by remember { mutableStateOf(false) }
            LaunchedEffect(model.entries.size) {
                if (model.entries.size == ROWS) {
                    // Allow the first layout to publish its scroll range before UI Automator reads it.
                    repeat(2) { withFrameNanos {} }
                    ready = true
                    recorder?.ready()
                }
            }
            CompositionLocalProvider(LocalBenchmarkTranscript provides { list ->
                DisposableEffect(list) {
                    recorder?.transcript = list
                    onDispose {
                        if (recorder?.transcript === list) recorder?.transcript = null
                    }
                }
            }) {
                PaseoContent(model, Modifier.semantics {
                    testTagsAsResourceId = true
                    if (ready) testTag = "benchmark_ready"
                })
            }
        }
    }

    private fun PaseoModel.openSample() {
        val host = Host("sample", "Offline", Endpoint("localhost"), "", "")
        val session = HostSession(host).apply {
            status = "Offline"
            spaces = List(8) { json("id" to "space-$it", "name" to "Workspace $it") }
            agents = List(80) {
                json("id" to "chat-$it", "workspaceId" to "space-${it / 10}",
                    "title" to "Conversation $it", "provider" to "codex", "status" to "idle")
            }
        }
        pool[host.uid] = session
        select(session)
        val sample = intent.getStringExtra("sample")
        val entries = List(ROWS) { i ->
            stressEntry(sample, i)?.let { return@List it }
            val turn = i / 2
            val user = i % 2 == 0
            val type = if (user) "user_message" else "assistant_message"
            val text = if (user) "第 $turn 轮，检查横屏布局与会话滚动。" else
                "### Layout review $turn\n\n" +
                    "Keep **reading position** stable as the window changes. " +
                    "多栏布局中，展开侧栏时保持当前段落可见。\n\n" +
                    "- Check the `LazyColumn` viewport\n- Verify the floating controls"
            Entry("row-$i", json("type" to type, "text" to text), "turn-$turn", i + 1L)
        }
        val key = Conversation(host.uid, session.spaces.first().id, session.agents.first().id)
        cache.recentChats.save(key, History("offline", 0L, ROWS.toLong(), null, entries), null)
        openChat(session.agents.first(), acknowledge = false)
    }

    private companion object { const val ROWS = 240 }
}
