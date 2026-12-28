package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.FILE_PREVIEW_LIMIT
import com.kevinzonda.paseo.core.protocol.htmlFileChanged
import com.kevinzonda.paseo.core.protocol.observeHtmlFile
import com.kevinzonda.paseo.feature.files.htmlFits
import com.kevinzonda.paseo.feature.files.isHtmlDocument
import com.kevinzonda.paseo.feature.media.*
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class HtmlTest {
    @Test fun detectDocumentsWithoutChangingLinkConsentOrLineTargets() {
        assertTrue(isHtmlDocument("report.HTM"))
        assertTrue(isHtmlDocument("report.Html"))
        assertTrue(isHtmlDocument("opaque-id", "Text/HTML; charset=utf-8"))
        assertFalse(isHtmlDocument("index.html.txt"))
        val uploaded = uploadedFileTarget("/other/id", "/work", "application/octet-stream", "plan.html")
        assertTrue(uploaded.htmlAttachment)
        assertEquals(LinkAction.ConfirmPreview, uploaded.linkAction())
        assertEquals(LinkAction.OpenBrowser, resolveRichTarget("https://example.org/page.html", "/work").linkAction())
        assertEquals(RichKind.BLOCKED, resolveRichTarget("data:text/html,hello", "/work").kind)
        val target = resolveRichTarget("./index.html#L7", "/work")
        assertEquals(7, target.lineStart)
        assertTrue(isHtmlDocument(target.path))
        assertNull(workspaceMediaTarget("index.html", "/work"))
    }

    @Test fun useWholeUtf8FileForPreviewAndKeepSourceLineBudget() {
        val page = "<script>" + " ".repeat(9000) + "</script>"
        val data = RichData(page.toByteArray(), "text/html", "index.html")
        assertEquals(page, richFileText(data))
        assertNotEquals(page, richTextLines(data).single())
        assertTrue(htmlFits("x".repeat(FILE_PREVIEW_LIMIT)))
        assertFalse(htmlFits("汉".repeat(FILE_PREVIEW_LIMIT / 3 + 1)))
    }

    @Test fun compareVersionsWithoutReloadingUnchangedReports() {
        val before = json("status" to "ready", "revision" to "1", "modifiedAt" to "now")
        assertFalse(htmlFileChanged(before, before))
        assertTrue(htmlFileChanged(before, json("status" to "ready", "revision" to "2")))
        assertTrue(htmlFileChanged(before, json("status" to "ready", "modifiedAt" to "later")))
        assertTrue(htmlFileChanged(before, json("status" to "missing")))
        assertFalse(htmlFileChanged(before, json("status" to "error")))
    }

    @Test fun observeReportAndReleaseOnClose() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1")
        runBlocking {
            val host = Host.create("html", parseEndpoint("127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864")))
            val daemon = Daemon(host, { _, _ -> })
            try {
                daemon.connect()
                daemon.subscribeSession()
                val cwd = daemon.rpc("fetch_workspaces_request", json("subscribe" to Json()))
                    .rows("entries").first { it.cwd.contains("paseo-native-test-") && it.cwd.endsWith("PaseoNative") }.cwd
                val report = File(cwd, uuid() + ".html")
                check(report.createNewFile())
                try {
                    report.writeText("<h1>First</h1>")
                    val changed = CompletableDeferred<Unit>()
                    val watch = launch { daemon.observeHtmlFile(cwd, report.name, null) { changed.complete(Unit) } }
                    try {
                        withTimeout(12000) {
                            var revision = 1
                            while (!changed.isCompleted) {
                                delay(500)
                                report.writeText("<h1>Latest " + (++revision) + "</h1>")
                            }
                        }
                    } finally {
                        watch.cancelAndJoin()
                    }
                    assertTrue(daemon.fileEvents.isEmpty())
                } finally {
                    report.delete()
                }
            } finally {
                daemon.close()
            }
        }
    }
}
