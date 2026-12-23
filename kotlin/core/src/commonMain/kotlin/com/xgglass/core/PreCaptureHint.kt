package com.xgglass.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the app is about to do when a pre-capture hint is requested. */
enum class CaptureAction {
    /** [GlassesClient.capturePhoto] was called. */
    PHOTO,

    /** [GlassesClient.startVideoStream] was called. */
    VIDEO_STREAM,
}

/**
 * A location supplied by the app for a pre-capture hint lookup.
 *
 * The SDK never reads the device location and never asks for location permission.
 * Coordinates are WGS 84 decimal degrees.
 */
data class CaptureLocation(
    val latitude: Double,
    val longitude: Double,
)

/**
 * The rule a source reports for taking photos or video at a place.
 *
 * - [ALLOWED]: the source states that capture is allowed.
 * - [RESTRICTED]: the source states conditions or limits on capture; see [PreCaptureHint.Found.details].
 * - [PROHIBITED]: the source states that capture is not allowed.
 *
 * A missing rule is never reported as [ALLOWED]. When no rule is known, the hint is
 * [PreCaptureHint.NoInformation].
 */
enum class CaptureRule {
    ALLOWED,
    RESTRICTED,
    PROHIBITED,
}

/**
 * Passed to a [PreCaptureHintHook].
 *
 * [location] is the value returned by the app's location provider, or null when the app
 * did not supply one.
 */
data class PreCaptureContext(
    val action: CaptureAction,
    val location: CaptureLocation? = null,
)

/**
 * What a [PreCaptureHintHook] reports back.
 *
 * The SDK does not interpret the hint and never changes capture because of it. The app
 * decides whether and how to show it.
 *
 * New subtypes may be added in minor releases; use an `else` branch when matching.
 */
sealed class PreCaptureHint {
    /**
     * A rule was found for the place.
     *
     * @property placeName the place name as reported by the source.
     * @property rule the rule the source reports for capture at this place.
     * @property details the source's own wording, when available, so the app can quote it.
     * @property sourceUrl a public page the app can link to for the source, when available.
     */
    data class Found(
        val placeName: String,
        val rule: CaptureRule,
        val details: String? = null,
        val sourceUrl: String? = null,
    ) : PreCaptureHint()

    /**
     * Nothing was found, no location was supplied, the lookup failed, or it timed out.
     *
     * This means "no information", never "allowed".
     */
    data object NoInformation : PreCaptureHint()
}

/**
 * Looks up a hint for the place where the app is about to capture.
 *
 * Implemented by the app, or by an adapter that reads a rule source. The SDK ships no
 * implementation and is not tied to any data source.
 *
 * Implementations should return quickly. The wrapper limits each lookup with its timeout,
 * but it cannot stop work that ignores cancellation, such as a blocking call.
 */
fun interface PreCaptureHintHook {
    /** Returns the hint for [context], or [PreCaptureHint.NoInformation] when nothing is known. */
    suspend fun hint(context: PreCaptureContext): PreCaptureHint
}

/**
 * Optional wrapper that lets an app receive a [PreCaptureHint] when a photo is requested or a
 * video stream starts.
 *
 * The wrapper is off by default: with `hook` set to null it behaves exactly like `delegate`,
 * and no existing [GlassesClient] or device adapter changes. When a hook is set,
 * [capturePhoto] and [startVideoStream] start the lookup in the background on `scope` and
 * then call `delegate` right away, so capture is never delayed or changed by the hook. The
 * result goes to `onHint`. Apps that want the hint earlier, for example when the capture
 * screen opens, can call [requestHint].
 *
 * Guarantees:
 * - The lookup runs on `hintDispatcher` (default [Dispatchers.Default]), so a hook that blocks
 *   its thread does not delay capture even when `scope` runs on the main thread.
 * - `locationProvider` and the hook share one `hintTimeoutMs` budget.
 * - A missing location provider result, a failure, or a timeout becomes
 *   [PreCaptureHint.NoInformation], never an "allowed" hint.
 * - The SDK never reads the device location. `locationProvider` is supplied by the app.
 *
 * @param delegate the real glasses client.
 * @param hook the lookup to run, or null to disable hints.
 * @param locationProvider supplied by the app. Called once per lookup to get a fresh location.
 *   If it throws, the lookup reports [PreCaptureHint.NoInformation] and the hook is not called.
 * @param onHint called with the context and the hint after each lookup started by
 *   [capturePhoto] or [startVideoStream]. It runs on `hintDispatcher`. Exceptions it throws are
 *   ignored. It is not called when `scope` is cancelled before the lookup finishes.
 * @param scope the scope that runs background lookups, for example an app or screen scope.
 * @param hintTimeoutMs time limit in milliseconds for one lookup, covering both
 *   `locationProvider` and the hook. Values of zero or less report [PreCaptureHint.NoInformation].
 * @param hintDispatcher dispatcher the lookup and `onHint` run on.
 */
class PreCaptureHintGlassesClient(
    private val delegate: GlassesClient,
    private val hook: PreCaptureHintHook? = null,
    private val locationProvider: suspend () -> CaptureLocation? = { null },
    private val onHint: (PreCaptureContext, PreCaptureHint) -> Unit = { _, _ -> },
    private val scope: CoroutineScope,
    private val hintTimeoutMs: Long = 2_000,
    private val hintDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : GlassesClient by delegate {

    override suspend fun capturePhoto(options: CaptureOptions): Result<CapturedImage> {
        notifyHint(CaptureAction.PHOTO)
        return delegate.capturePhoto(options)
    }

    override suspend fun startVideoStream(options: VideoStreamOptions): Result<VideoStreamSession> {
        notifyHint(CaptureAction.VIDEO_STREAM)
        return delegate.startVideoStream(options)
    }

    /**
     * Runs the hint lookup for [action] and returns its result, for apps that want the hint
     * before capture.
     *
     * Uses the same location provider, dispatcher, timeout, and [PreCaptureHint.NoInformation]
     * fallback as the background lookup. It does not call `onHint`. Returns
     * [PreCaptureHint.NoInformation] when no hook is set. If the calling coroutine is cancelled,
     * the cancellation is rethrown.
     */
    suspend fun requestHint(action: CaptureAction): PreCaptureHint {
        if (hook == null) return PreCaptureHint.NoInformation
        return lookup(action).hint
    }

    private fun notifyHint(action: CaptureAction) {
        if (hook == null) return
        scope.launch {
            val result = lookup(action)
            try {
                onHint(result.context, result.hint)
            } catch (e: CancellationException) {
                // A callback that cancelled itself is ignored, but cancelling this scope still ends the job.
                currentCoroutineContext().ensureActive()
            } catch (e: Exception) {
                // A failing callback must never crash the app's scope.
            }
        }
    }

    private class LookupResult(val context: PreCaptureContext, val hint: PreCaptureHint)

    private suspend fun lookup(action: CaptureAction): LookupResult {
        val currentHook = hook
        var context = PreCaptureContext(action)
        if (currentHook == null || hintTimeoutMs <= 0) {
            return LookupResult(context, PreCaptureHint.NoInformation)
        }
        val hint = withContext(hintDispatcher) {
            try {
                withTimeoutOrNull(hintTimeoutMs) {
                    val location = locationProvider()
                    context = PreCaptureContext(action, location)
                    currentHook.hint(context)
                } ?: PreCaptureHint.NoInformation
            } catch (e: TimeoutCancellationException) {
                // A timeout raised inside the location provider or the hook, for example by their own
                // withTimeout. If this coroutine itself was cancelled, rethrow instead.
                currentCoroutineContext().ensureActive()
                PreCaptureHint.NoInformation
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PreCaptureHint.NoInformation
            }
        }
        return LookupResult(context, hint)
    }
}
