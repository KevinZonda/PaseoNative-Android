package com.kevinzonda.paseo

import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import com.kevinzonda.paseo.feature.files.HTML_ADDRESS
import com.kevinzonda.paseo.feature.files.DocumentPreviews
import com.kevinzonda.paseo.feature.files.htmlWebView
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class HtmlPreviewTest {
    @get:Rule val compose = createComposeRule()

    @Test fun remountRestoresReadingPositionAndKeepsSeparateLinkState() {
        val readers = DocumentPreviews()
        val state = readers.open("demo.html", false, false)
        state.full = true
        val linked = readers.open("demo.html", true, true)
        assertTrue(linked.source)
        assertFalse(state.source)
        assertTrue(readers.open("demo.html", false, false).full)
        var generation by mutableIntStateOf(0)
        var view: WebView? = null
        compose.setContent {
            if (generation >= 0) key(generation) {
                val height = if (generation == 0) 16000 else 32000
                AndroidView(
                    factory = { context ->
                        htmlWebView(context, "<body style='height:${height}px'>test", state::restore) {
                            error("HTML failed")
                        }.also { view = it }
                    },
                    modifier = Modifier.fillMaxSize(), onRelease = { it.destroy() },
                )
            }
        }
        try {
            compose.waitUntil(10000) {
                compose.runOnUiThread {
                    view?.scrollBy(0, 10)
                    state.scrollFraction > 0f
                }
            }
            compose.runOnIdle { view!!.scrollTo(0, 1000) }
            compose.waitUntil(5000) { compose.runOnUiThread { view!!.scrollY == 1000 } }
            compose.runOnIdle { generation++ }
            compose.waitUntil(10000) { compose.runOnUiThread { (view?.scrollY ?: 0) > 1800 } }
        } finally {
            compose.runOnIdle { generation = -1 }
            compose.waitForIdle()
        }
        readers.close(false, state)
        assertFalse(readers.open("demo.html", false, false).full)
        assertSame(linked, readers.open("demo.html", true, false))
    }

    @Test fun inlineInteractivityAndPageIsolation() {
        val page = """<!doctype html><style>button{color:rgb(1,2,3)}</style>
            <button id="run" onclick="this.textContent='done'">run</button>
            <a id="jump" href="#summary">jump</a><p id="summary">end</p>
            <script>
            window.oldValue = localStorage.getItem('test');
            localStorage.setItem('test', 'one');
            window.ready = true;
            </script>"""
        var generation by mutableIntStateOf(0)
        var view: WebView? = null
        var failed = false
        compose.setContent {
            if (generation >= 0) key(generation) {
                AndroidView(
                    factory = { context ->
                        htmlWebView(context, page) { failed = true }.also { view = it }
                    },
                    modifier = Modifier.fillMaxSize(), onRelease = { it.destroy() },
                )
            }
        }
        fun js(code: String): String {
            val result = LinkedBlockingQueue<String>()
            compose.runOnUiThread { checkNotNull(view).evaluateJavascript(code) { result.offer(it ?: "null") } }
            return checkNotNull(result.poll(5, TimeUnit.SECONDS))
        }
        fun loaded() {
            compose.waitForIdle()
            compose.waitUntil(15000) { js("window.ready === true") == "true" }
            assertEquals("null", js("window.oldValue"))
        }
        try {
            loaded()
            assertEquals("\"null\"", js("window.origin"))
            assertEquals("\"one\"", js("localStorage.getItem('test')"))
            assertEquals("\"rgb(1, 2, 3)\"", js("getComputedStyle(document.querySelector('button')).color"))
            assertEquals("\"done\"", js("run.click(); run.textContent"))
            js("jump.click()")
            compose.waitUntil(5000) { js("location.hash") == "\"#summary\"" }
            js("fetch('https://example.invalid/').catch(()=>window.refused=true)")
            compose.waitUntil(5000) { js("window.refused === true") == "true" }
            js("location.href='https://example.invalid/'")
            compose.waitForIdle()
            compose.runOnIdle {
                val web = checkNotNull(view)
                assertTrue(web.url.orEmpty().startsWith(HTML_ADDRESS))
                assertTrue(web.settings.blockNetworkLoads)
                assertFalse(web.settings.allowFileAccess)
                assertFalse(web.settings.allowContentAccess)
                assertFalse(web.settings.domStorageEnabled)
                assertFalse(failed)
                generation++
            }
            loaded()
        } finally {
            compose.runOnIdle { generation = -1 }
            compose.waitForIdle()
        }
    }
}
