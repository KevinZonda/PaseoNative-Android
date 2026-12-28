package com.kevinzonda.paseo

import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.feature.media.tabletImageHeight
import org.junit.Assert.assertEquals
import org.junit.Test

class TabletImageHeightTest {
    @Test fun singleImageUsesThePaneButLeavesRoomForTheConversation() {
        assertEquals(270.dp, tabletImageHeight(480.dp, 800.dp, single = true))
        assertEquals(360.dp, tabletImageHeight(960.dp, 800.dp, single = true))
        assertEquals(420.dp, tabletImageHeight(960.dp, 1200.dp, single = true))
    }

    @Test fun twoRowsShareTheSingleImageBudgetIncludingTheirGap() {
        val row = tabletImageHeight(420.dp, 800.dp, single = false)
        assertEquals(360.dp, row * 2 + 4.dp)
        assertEquals(100.dp, tabletImageHeight(160.dp, 480.dp, single = false))
    }
}
