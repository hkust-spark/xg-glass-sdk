package com.xgglass.core.android

import com.xgglass.core.GlassesError
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmPlaybackTest {
    private val playback = PcmPlayback()

    @Test
    fun returnsTheResultOfTheClip() = runBlocking {
        assertTrue(playback.track { Result.success(Unit) }.isSuccess)
        assertEquals(
            GlassesError.Busy,
            playback.track { Result.failure(GlassesError.Busy) }.exceptionOrNull(),
        )
    }

    @Test
    fun stopEndsEveryClipButNotTheirCallers() = runBlocking {
        val clips = List(2) {
            async(start = CoroutineStart.UNDISPATCHED) { playback.track { awaitCancellation() } }
        }

        playback.stop()

        clips.forEach { assertTrue(it.await().exceptionOrNull() is GlassesError.Transport) }
        assertTrue(playback.track { Result.success(Unit) }.isSuccess)
    }

    @Test
    fun aCancelledCallerIsNotReportedAsInterrupted() = runBlocking {
        var clipEnded = false
        var result: Result<Unit>? = null
        val caller = launch {
            result = playback.track {
                try {
                    awaitCancellation()
                } finally {
                    clipEnded = true
                }
            }
        }

        yield() // the caller starts
        yield() // the clip starts
        caller.cancelAndJoin()

        assertTrue(clipEnded)
        assertNull(result)
    }
}
