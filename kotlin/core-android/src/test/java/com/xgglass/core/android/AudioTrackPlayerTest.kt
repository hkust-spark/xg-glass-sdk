package com.xgglass.core.android

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioTrackPlayerTest {
    @Test
    fun waitsOnlyForTheUnplayedTail() {
        assertEquals(500L, remainingPlaybackMs(totalFrames = 160_000, playedFrames = 152_000, sampleRate = 16_000))
    }

    @Test
    fun waitsForTheWholeClipWhenPlaybackHasNotStarted() {
        assertEquals(250L, remainingPlaybackMs(totalFrames = 4_000, playedFrames = 0, sampleRate = 16_000))
    }

    @Test
    fun neverReturnsANegativeWait() {
        assertEquals(0L, remainingPlaybackMs(totalFrames = 100, playedFrames = 200, sampleRate = 16_000))
        assertEquals(0L, remainingPlaybackMs(totalFrames = 100, playedFrames = 0, sampleRate = 0))
    }
}
