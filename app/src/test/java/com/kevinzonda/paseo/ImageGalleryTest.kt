package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.ExplorerEntry
import com.kevinzonda.paseo.core.protocol.FILE_PREVIEW_LIMIT
import com.kevinzonda.paseo.feature.files.ExplorerSort
import com.kevinzonda.paseo.feature.media.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ImageGalleryTest {
    private val cwd = "/repo"
    private fun message(id: String, text: String, type: String = "assistant_message") =
        Entry(id, json("type" to type, "text" to text), "", 0)

    private fun tile(path: String) = ImageTile(resolveRichTarget("./$path", cwd), path)

    @Test fun openingAGroupPreservesTilesAndScopesRepeatedPathsToMessages() {
        val initial = listOf(tile("one.png"), tile("two.png"))
        val entries = listOf(
            message("a", "![before](./photo.png) ![same](./photo.png)"),
            message("b", "![old](./old.png)"),
            message("tool", "![output](./tool.png)", "tool_call"),
            message("c", "`![code](./code.png)` ![invalid](../oops.png) ![after](./photo.png)"),
            message("d", "![web](https://example.com/image.png) ![other](/other/private.png)"),
        )
        val pages = transcriptImagePages(entries, "b", cwd, initial)
        assertEquals(listOf("before", "one.png", "two.png", "after", "web", "other"), pages.map { it.label })
        assertSame(initial[0], pages[1])
        assertSame(initial[1], pages[2])
        assertEquals("a", pages[0].messageId)
        assertEquals("c", pages[3].messageId)
        assertTrue(pages[4].pending && pages[5].pending)
        assertTrue(pages.filterNot { it in initial }.all { it.viewerOnly && !it.workspace })
        assertSame(initial, transcriptImagePages(entries, "different", cwd, initial))
    }

    @Test fun markdownAutolinksAreNotSkippedWhenTheMessageHasNoBrackets() {
        val entries = listOf(message("first", "<https://example.com/a.jpeg>"), message("anchor", ""))
        val pages = transcriptImagePages(entries, "anchor", cwd, listOf(tile("last.png")))
        assertEquals(2, pages.size)
        assertEquals("first", pages.first().messageId)
        assertTrue(pages.first().pending)
    }

    @Test fun uploadsKeepTheirIdsAndLaterAppendsDoNotMovePages() = runBlocking {
        val receipt = json("id" to "upload", "path" to "photo.jpg", "fileName" to "sent.jpg")
        val images = JSONArray().put(receipt).put(receipt).put(json("path" to "../private.jpg"))
        val user = Entry("user", json("type" to "user_message", "images" to images), "", 0)
        var rows = listOf(user, message("anchor", "![anchor](./anchor.png)"))
        val initial = listOf(tile("anchor.png"))
        val expand = ImageHistory("anchor") { rows }.expand(cwd, initial)
        rows = rows + message("later", "![added](./new.png)")
        val pages = expand()
        assertEquals(listOf("sent.jpg", "anchor.png"), pages.map { it.label })
        assertEquals("upload", pages.first().uploadId)
        assertSame(initial.single(), pages.last())
    }

    @Test fun folderUsesTheExplorerSortAndLiteralNamesWithoutLeavingTheDirectory() {
        val opened = tile("dir/mid.png")
        fun file(path: String, size: Long = 1, directory: Boolean = false) =
            ExplorerEntry(path, directory, size, "")
        val files = listOf(
            file("dir/mid.png", 2), file("dir/100%#1.png"), file("dir/.private.jpg"),
            file("dir/big.jpg", 3), file("dir/oversized.png", FILE_PREVIEW_LIMIT + 1L),
            file("dir/folder.png", directory = true), file("dir/clip.mp4"),
            file("dir/nested/other.jpg"), file("dir/..\\secret.jpg"), file("unrelated.jpg"),
        )
        val pages = folderImagePages(files, cwd, opened, ExplorerSort.Size, descending = true, hidden = false)
        assertEquals(listOf("dir/big.jpg", "dir/mid.png", "dir/100%#1.png"), pages.map { it.target.path })
        assertSame(opened, pages[1])
        assertTrue(pages.filterNot { it === opened }.all { it.viewerOnly && it.workspace && !it.pending })
        val withHidden = folderImagePages(files, cwd, opened, ExplorerSort.Name, descending = false, hidden = true)
        assertEquals("dir/.private.jpg", withHidden.first().target.path)
        val stale = folderImagePages(files.drop(1), cwd, opened, ExplorerSort.Name, false, true)
        assertEquals(listOf(opened), stale)
    }
}
