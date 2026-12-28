package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.feature.terminal.canWriteTerminal
import com.kevinzonda.paseo.feature.terminal.terminalDirectory
import com.kevinzonda.paseo.feature.terminal.terminalRestoreOptions
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class HostProjectActionsTest {
    @Test
    fun directPermissionsAndDaemonVersionLimitHostActions() {
        val info = json("permissions" to JSONArray(listOf("workspace.read", "hub.execute")))
        assertFalse(info.canOpenHostProject())
        assertFalse(info.canUseRemoteEditor())
        assertFalse(info.canWriteTerminal())
        info.put("permissions", JSONArray(listOf("workspace.read", "workspace.manage")))
        assertTrue(info.canOpenHostProject())
        assertFalse(info.canUseRemoteEditor())
        info.put("permissions", JSONArray(listOf("workspace.read", "workspace.write")))
        assertFalse(info.canOpenHostProject())
        assertTrue(info.canWriteTerminal())
        assertTrue(info.put("version", "v0.1.87").canUseRemoteEditor())
        assertFalse(info.put("version", "0.1.88").canUseRemoteEditor())
        assertFalse(info.put("version", "0.23.0-dev").canUseRemoteEditor())
    }

    @Test
    fun legacyEditorsReceiveAbsoluteHostPathsOnlyInsideWorkspace() {
        val request = hostEditorRequest("C:\\apps\\p", "src/code.kt", "idea")
        assertEquals("C:\\apps\\p\\src\\code.kt", request.str("path"))
        assertEquals("idea", request.str("editorId"))
        assertEquals("open", request.str("mode"))
        assertEquals("/home/p", hostEditorRequest("/home/p", ".", "code").str("path"))
        for (path in listOf("../etc", "/other/root", "C:\\other", "x/../y"))
            assertTrue(runCatching { hostEditorRequest("/home/p", path, "code") }.isFailure)
        val editors = Json("""{"editors":[{"id":"idea"},{"id":"idea"},{"id":" "},{"id":"code"}]}""")
        assertEquals(listOf("idea", "code"), editors.remoteEditors().map { it.id })
    }

    @Test
    fun openedProjectUsesTheWorkspaceReturnedByTheHost() {
        val result = Json("""{"workspace":{"id":"existing","workspaceDirectory":"/home/p"}}""")
        assertEquals("existing", result.openedProjectWorkspace().id)
        assertTrue(runCatching { json("workspace" to json("cwd" to "/home/p")).openedProjectWorkspace() }.isFailure)
    }

    @Test
    fun readOnlyTerminalNeverRequestsSizeOwnership() {
        assertFalse(terminalRestoreOptions(44, 23, false).has("size"))
        assertEquals(44, terminalRestoreOptions(44, 23, true).obj("size").getInt("cols"))
    }

    @Test
    fun directoryUpdatesStayWithTheirSubscriptionAndWorkspace() {
        val update = Json("""{"subscriptionId":"s","workspaceId":"w","terminals":[
            {"id":"mine","workspaceId":"w"},{"id":"foreign","workspaceId":"other"},{"id":"legacy"}]}""")
        assertNull(update.terminalDirectory("w", "stale"))
        assertNull(update.terminalDirectory("other", "s"))
        assertEquals(listOf("mine", "legacy"), update.terminalDirectory("w", "s")?.map { it.id })
        assertNull(Json().terminalDirectory("w", ""))
    }

    @Test
    fun capturePagesUseInclusiveIndicesAndPreserveBlankLines() {
        val latest = terminalCaptureRequest("t", -1)
        assertEquals(-500, latest.getInt("start"))
        assertEquals(-1, latest.getInt("end"))
        assertTrue(latest.getBoolean("stripAnsi"))
        assertEquals(0, terminalCaptureRequest("t", 37).getInt("start"))
        assertEquals(3, terminalCaptureRequest("t", 502).getInt("start"))
        val reply = Json("""{"terminalId":"t","totalLines":3,"lines":["one","","three"]}""")
        val page = reply.terminalCapturePage("t", -1)
        assertEquals(TerminalCapturePage(0, 2, 3, "one\n\nthree"), page)
        assertTrue(runCatching { reply.terminalCapturePage("wrong", -1) }.isFailure)
    }
}
