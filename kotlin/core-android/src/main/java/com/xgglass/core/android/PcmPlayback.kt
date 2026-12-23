package com.xgglass.core.android

import com.xgglass.core.GlassesError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope

/** The PCM clips one client is playing, so that a new clip or `disconnect()` can stop them. */
class PcmPlayback {
    private val active = mutableSetOf<Job>()

    /** Stop everything that is playing. Those `playAudio` calls fail with a transport error. */
    fun stop() {
        synchronized(active) { active.toList() }.forEach { it.cancel() }
    }

    internal suspend fun track(play: suspend () -> Result<Unit>): Result<Unit> = supervisorScope {
        val clip = async { play() }
        synchronized(active) { active += clip }
        try {
            clip.await()
        } catch (_: CancellationException) {
            // Still active means that stop() cancelled the clip, not that the caller was cancelled.
            currentCoroutineContext().ensureActive()
            Result.failure(GlassesError.Transport("PCM audio playback was interrupted"))
        } finally {
            synchronized(active) { active -= clip }
        }
    }
}
