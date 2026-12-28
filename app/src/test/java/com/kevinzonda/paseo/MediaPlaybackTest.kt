package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.media.mediaClock
import com.kevinzonda.paseo.feature.media.mediaSeek
import com.kevinzonda.paseo.feature.media.mediaSkip
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaPlaybackTest {
    @Test
    fun doubleTapSkipsTenSecondsFromTheLatestPlayhead() {
        val start = mediaSeek(90_000L, .25f)
        val next = mediaSkip(start, 90_000L, forward = true)
        assertEquals(32_500L, next)
        assertEquals(start, mediaSkip(next, 90_000L, forward = false))
        assertEquals("0:42", mediaClock(mediaSkip(next, 90_000L, forward = true)))
    }

    @Test
    fun skipClampsShortClipsAndUnknownDurations() {
        assertEquals(0L, mediaSkip(123L, 800L, forward = false))
        assertEquals(800L, mediaSkip(123L, 800L, forward = true))
        assertEquals(0L, mediaSkip(0L, Long.MIN_VALUE + 1, forward = true))
        assertEquals(0L, mediaSkip(100L, 0L, forward = false))
        assertEquals(Long.MAX_VALUE, mediaSkip(Long.MAX_VALUE - 1, Long.MAX_VALUE, forward = true))
    }
}
