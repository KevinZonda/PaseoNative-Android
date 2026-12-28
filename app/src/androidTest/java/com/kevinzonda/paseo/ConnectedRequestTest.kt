package com.kevinzonda.paseo

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.ui.Request
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test

class ConnectedRequestTest {
    @get:Rule val compose = createComposeRule()

    @Test fun reconnectToSameHostHidesOldResultsWhileReloading() {
        val host = Host(uuid(), "Test", Endpoint("ws://localhost:1"), "", "")
        val first = Daemon(host, { _, _ -> })
        val second = Daemon(host, { _, _ -> })
        var client by mutableStateOf(first)
        val fresh = CompletableDeferred<String>()
        try {
            compose.setContent {
                Request(client, "plugin", load = { if (it === first) "old" else fresh.await() }) {
                    BasicText(it)
                }
            }
            compose.onNodeWithText("old").assertExists()
            compose.runOnIdle { client = second }
            compose.onNodeWithText("old").assertDoesNotExist()
            fresh.complete("new")
            compose.waitUntil(5_000) { compose.onAllNodesWithText("new").fetchSemanticsNodes().isNotEmpty() }
        } finally {
            first.close()
            second.close()
        }
    }
}
