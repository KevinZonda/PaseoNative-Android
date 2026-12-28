package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.feature.chat.PrefetchOlderMessages
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class HistoryPagingTest {
    @get:Rule val compose = createComposeRule()
    private val list = LazyListState()
    private var count by mutableIntStateOf(20)
    private var loading by mutableStateOf(false)
    private val requests = mutableListOf<Int>()

    private fun show() {
        compose.setContent {
            if (!loading) PrefetchOlderMessages(list, count, 100L - count) {
                requests.add(count)
                loading = true
            }
            LazyColumn(Modifier.size(200.dp, 200.dp), state = list, reverseLayout = true) {
                items(count, key = { "message-$it" }) { Spacer(Modifier.height(50.dp)) }
                if (loading) item("more") { Spacer(Modifier.height(44.dp)) }
            }
        }
    }

    @Test fun prefetchOnceAtThreeRowsAndKeepTheVisibleMessageOffset() {
        show()
        compose.runOnIdle { list.requestScrollToItem(11, 10) }
        compose.runOnIdle {
            assertTrue(requests.isEmpty())
            list.requestScrollToItem(12, 10)
        }
        compose.waitUntil { loading }
        compose.runOnIdle {
            assertEquals(listOf(20), requests)
            count += 12
            loading = false
        }
        compose.runOnIdle {
            assertEquals(12, list.firstVisibleItemIndex)
            assertEquals(10, list.firstVisibleItemScrollOffset)
            assertEquals(listOf(20), requests)
            list.requestScrollToItem(25)
        }
        compose.waitUntil { loading }
        compose.runOnIdle { assertEquals(listOf(20, 32), requests) }
    }

    @Test fun aShortPageFillsTheViewportButDoesNotDrainTheHistoryAtTheBottom() {
        count = 2
        show()
        compose.waitUntil { loading }
        compose.runOnIdle {
            count = 6
            loading = false
        }
        compose.runOnIdle {
            assertEquals(listOf(2), requests)
            assertEquals(0, list.firstVisibleItemIndex)
            list.requestScrollToItem(1)
        }
        compose.waitUntil { loading }
        compose.runOnIdle { assertEquals(listOf(2, 6), requests) }
    }
}
