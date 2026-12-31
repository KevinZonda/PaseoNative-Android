package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.preference.ActivityFrameRate
import com.kevinzonda.paseo.design.ActivityFramePacer
import org.junit.Assert.*
import org.junit.Test

class ActivityFramePacerTest {
    @Test fun fixedRatesRespectDisplayVsyncAndMaxTakesEveryFrame() {
        for (hz in listOf(48, 60, 90, 120, 144)) {
            for (rate in ActivityFrameRate.entries) {
                val pacer = ActivityFramePacer()
                var updates = 0
                var callbacks = 0
                var resume = 0L
                repeat(hz * 10) { i ->
                    val time = i * 1_000_000_000L / hz
                    if (time >= resume) {
                        callbacks++
                        if (pacer.due(time, rate)) updates++
                        resume = time + pacer.sleepMs(time) * 1_000_000L
                    }
                }
                val target = if (rate == ActivityFrameRate.Highest) hz else minOf(hz, rate.fps)
                assertEquals("$rate on $hz Hz", target * 10, updates)
                if (hz >= 60 && rate.fps in 15..30) assertTrue(callbacks < hz * 10)
            }
        }
    }

    @Test fun longStallsAndRateChangesDoNotQueueCatchUpFrames() {
        val pacer = ActivityFramePacer()
        assertTrue(pacer.due(0L, ActivityFrameRate.Fps15))
        assertTrue(pacer.due(8_000_000L, ActivityFrameRate.Fps60))
        assertTrue(pacer.due(500_000_000L, ActivityFrameRate.Fps60))
        assertFalse(pacer.due(508_000_000L, ActivityFrameRate.Fps60))
        assertTrue(pacer.due(516_666_666L, ActivityFrameRate.Fps60))
    }
}
