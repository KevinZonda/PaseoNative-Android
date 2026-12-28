package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.HostDirectory
import com.kevinzonda.paseo.core.protocol.validFolderName
import com.kevinzonda.paseo.feature.workspace.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class HostDirectoryTest {
    private fun folder(path: String) = requireNotNull(HostDirectory.parse(path))

    @Test fun rootsAndBreadcrumbsBelongToTheRemoteMachine() {
        assertEquals(listOf("/", "/src", "/src/中文 项目"),
            folder("/src/中文 项目/").ancestors().map { it.path })
        assertEquals(listOf("C:\\", "C:\\Users", "C:\\Users\\me"),
            folder("C:/Users\\me\\").ancestors().map { it.path })
        assertEquals("\\\\host\\share\\", folder("//host/share/sub").parent?.path)
        assertEquals("~/src", folder("~").child("src").path)
        for (root in listOf("/", "D:\\", "~", "//host/share")) assertNull(folder(root).parent)
        for (invalid in listOf("", "C:", "D:src", "../test", "/a/../b", "~user", "//host"))
            assertNull(invalid, HostDirectory.parse(invalid))
    }

    @Test fun folderCreationOnlyAcceptsSingleNames() {
        for (bad in listOf("", " ", ".", "..", " folder", "folder ", "a/b", "a\\b", "C:tmp", "\u0000"))
            assertFalse(bad, validFolderName(bad))
        assertTrue(validFolderName("项目 1"))
        assertTrue(validFolderName(".hidden"))
    }

    @Test fun listingIsImmediateFoldersOnlyAndCanBeFilteredAndSorted() {
        val data = Json("""{"directory":{"entries":[
            {"path":"src","kind":"directory","modifiedAt":"2026-11-02"},
            {"path":"assets","kind":"directory","modifiedAt":"2026-11-01"},
            {"path":"src/other","kind":"directory"},{"path":"../bad","kind":"directory"},
            {"path":"src","kind":"directory"},{"path":"README.md","kind":"file"},
            {"path":".git","kind":"file"},{"path":".cache","kind":"directory"}
        ]}}""").hostFolders("/project")
        assertTrue(data.git)
        assertEquals(listOf("assets", "src"), data.visible("", false, false).map { it.name })
        assertEquals("src", data.visible("", false, true).first().name)
        assertEquals(".cache", data.visible("CACH", true, false).single().name)
        assertTrue(data.visible("cache", false, false).isEmpty())
        assertThrows(IllegalStateException::class.java) { Json().hostFolders("/") }
    }

    @Test fun browseAndCreateProjectsOnFixtureHost() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1")
        runBlocking {
            val endpoint = parseEndpoint("127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864"))
            val daemon = Daemon(Host.create("fixture", endpoint), { _, _ -> })
            try {
                val info = daemon.connect()
                daemon.subscribeSession()
                val workspace = daemon.rpc("fetch_workspaces_request", json("subscribe" to Json()))
                    .rows("entries").first { it.title == "Paseo Native" }
                val repo = folder(workspace.cwd)
                val parent = checkNotNull(repo.parent)
                assertTrue(parent.path.contains("paseo-native-test-"))
                assertTrue(daemon.listHostFolders(parent).entries.any { it.name == repo.name })
                assertTrue(daemon.listHostFolders(repo).git)
                val git = daemon.selectHostProject(repo, null)
                assertEquals("git", git.str("projectKind"))
                assertEquals(repo, folder(git.str("projectRootPath")))
                val name = "测试 folder " + uuid()
                val created = daemon.selectHostProject(parent, name)
                val target = DraftPlacement(null, json("placement" to created), info)
                assertTrue(target.ready)
                assertEquals(parent.child(name), folder(target.source().str("path")))
                assertTrue(daemon.listHostFolders(parent.child(name)).entries.isEmpty())
                assertFalse(Placement.Branch in target.choices)
            } finally {
                daemon.close()
            }
        }
    }
}
