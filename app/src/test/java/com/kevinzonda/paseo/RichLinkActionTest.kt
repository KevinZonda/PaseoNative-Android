package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.downloadSize
import com.kevinzonda.paseo.feature.media.LinkAction
import com.kevinzonda.paseo.feature.media.linkAction
import com.kevinzonda.paseo.feature.media.resolveRichTarget
import org.junit.Assert.*
import org.junit.Test

class RichLinkActionTest {
    private fun action(raw: String) = resolveRichTarget(raw, "/work").linkAction()

    @Test fun packagesAndArchivesOnlyOfferDownload() {
        for (path in listOf("./preview/new-chat/app-debug.apk", "build%20name.APK", "lib.zip",
            "release.tar.gz", "versions/a.aab", "app.exe", "app.apk#L1", "/outside/a.zip")) {
            assertEquals(path, LinkAction.Download, action(path))
        }
    }

    @Test fun supportedFilesOpenDirectlyWithoutWeakeningConsent() {
        for (path in listOf("README.md", "src/test.kt:3", "img.png", "doc.pdf", "movie.mp4",
            "audio.flac", "script", "Dockerfile", "a.apk.txt", "folder.zip/notes")) {
            assertEquals(path, LinkAction.Preview, action(path))
        }
        assertEquals(LinkAction.ConfirmPreview, action("/elsewhere/doc.pdf"))
        assertEquals(LinkAction.ConfirmPreview, action("/elsewhere/test.kt#L9"))
        assertEquals(LinkAction.OpenBrowser, action("https://example.org/download.apk"))
        assertEquals(LinkAction.OpenBrowser, action("https://example.org/test.png"))
    }

    @Test fun sizeMatchesOnlyTheRequestedFileAndMissingSizeIsNotZero() {
        val rows = listOf(
            json("kind" to "file", "path" to "other/a.zip", "size" to 4),
            json("kind" to "directory", "path" to "out/a.zip", "size" to 12),
            json("kind" to "file", "path" to "out/b.zip"),
            json("kind" to "file", "path" to "out/c.zip", "size" to 0),
            json("kind" to "file", "path" to "/work/out/a.zip", "size" to 5_000_000_000L),
        )
        assertEquals(5_000_000_000L, downloadSize(rows, "/work", "out/a.zip"))
        assertNull(downloadSize(rows, "/work", "out/b.zip"))
        assertEquals(0L, downloadSize(rows, "/work", "out/c.zip"))
        assertNull(downloadSize(rows, "/work", "out/missing.zip"))
    }
}
