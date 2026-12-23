package com.xgglass.device.rayneo.runtime

import com.xgglass.core.CapturedImage
import com.xgglass.core.GlassesError
import com.xgglass.core.GlassesModel
import com.xgglass.core.VideoFrame
import com.xgglass.core.VideoFrameRateTier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal object RayNeoVideoStreamPolicy {
    fun framesPerSecond(tier: VideoFrameRateTier): Int =
        when (tier) {
            VideoFrameRateTier.SLOW -> 1
            VideoFrameRateTier.LOW -> 3
            VideoFrameRateTier.MEDIUM -> 8
            VideoFrameRateTier.HIGH -> 15
            VideoFrameRateTier.NATIVE -> 15
        }

    fun frameIntervalMs(tier: VideoFrameRateTier): Long {
        val fps = framesPerSecond(tier)
        return (1_000L / fps).coerceAtLeast(1L)
    }
}

/**
 * Owns the single active stream from the moment its camera starts opening, so that stopping the
 * session always reaches the camera, even before the first frame.
 */
internal class RayNeoVideoStreamSlot<S : Any, H : Any> {
    private val lock = Any()
    private var active = false
    private var session: S? = null
    private var handle: H? = null

    fun tryAcquire(): Boolean = synchronized(lock) {
        if (active) false else true.also { active = true }
    }

    fun isActive(): Boolean = synchronized(lock) { active }

    fun attachSession(newSession: S) = synchronized(lock) { session = newSession }

    /** Returns false when [owner] was already stopped; the camera must then not be opened. */
    fun attachHandle(owner: S, newHandle: H): Boolean = synchronized(lock) {
        if (session !== owner) false else true.also { handle = newHandle }
    }

    /**
     * If [owner] still owns the slot, runs [stop] and then frees the slot. Later calls do nothing.
     * The handle is null when the camera was never opened.
     */
    fun close(owner: S, stop: (H?) -> Unit) {
        val owned = synchronized(lock) {
            if (session !== owner) return
            session = null
            handle.also { handle = null }
        }
        try {
            stop(owned)
        } finally {
            release()
        }
    }

    /** Frees a slot whose start failed before a session was attached. */
    fun release() = synchronized(lock) { active = false }
}

internal class RayNeoVideoFrameCaptureCache {
    private val lock = Any()
    private var latestFrame: VideoFrame? = null
    private var nextFrame: CompletableDeferred<VideoFrame>? = null

    fun update(frame: VideoFrame) {
        if (frame.endOfStream) return
        val waiter = synchronized(lock) {
            latestFrame = frame
            nextFrame.also { nextFrame = null }
        }
        waiter?.complete(frame)
    }

    suspend fun capture(timeoutMs: Long, sourceModel: GlassesModel): Result<CapturedImage> {
        val frame = awaitLatestOrNext(timeoutMs)
            ?: return Result.failure(GlassesError.Timeout("capturePhoto"))
        return Result.success(frame.toCapturedImage(sourceModel))
    }

    private suspend fun awaitLatestOrNext(timeoutMs: Long): VideoFrame? {
        var waiter: CompletableDeferred<VideoFrame>? = null
        val cached = synchronized(lock) {
            latestFrame ?: run {
                val next = nextFrame?.takeIf { it.isActive }
                    ?: CompletableDeferred<VideoFrame>().also { nextFrame = it }
                waiter = next
                null
            }
        }
        if (cached != null) return cached
        return withTimeoutOrNull(timeoutMs) { waiter?.await() }
    }

    private fun VideoFrame.toCapturedImage(sourceModel: GlassesModel): CapturedImage =
        CapturedImage(
            jpegBytes = bytes,
            width = format.width,
            height = format.height,
            rotationDegrees = rotationDegrees,
            sourceModel = sourceModel,
        )
}
