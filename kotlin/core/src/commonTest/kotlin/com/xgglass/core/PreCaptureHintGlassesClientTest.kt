package com.xgglass.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PreCaptureHintGlassesClientTest {

    private val found = PreCaptureHint.Found(
        placeName = "Example Museum",
        rule = CaptureRule.RESTRICTED,
        details = "No flash photography",
        sourceUrl = "https://example.org/rules",
    )

    // region Results and forwarding

    @Test
    fun capturePhotoForwardsTheDelegateResultAndReportsTheHint() = runBlocking {
        val delivered = CompletableDeferred<Unit>()
        val delegate = FakeClient()
        val hints = mutableListOf<Pair<PreCaptureContext, PreCaptureHint>>()
        val client = wrapper(
            delegate = delegate,
            hook = { found },
            locationProvider = { CaptureLocation(51.5, -0.12) },
            onHint = { context, hint -> hints += context to hint; delivered.complete(Unit) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )

        val result = client.capturePhoto()
        withTimeout(5_000) { delivered.await() }

        assertSame(delegate.photo, result.getOrThrow())
        assertEquals(1, delegate.photoCalls)
        assertEquals(listOf<Pair<PreCaptureContext, PreCaptureHint>>(PreCaptureContext(CaptureAction.PHOTO, CaptureLocation(51.5, -0.12)) to found), hints)
    }

    @Test
    fun startVideoStreamForwardsTheDelegateResultAndReportsTheHint() = runBlocking {
        val delivered = CompletableDeferred<Unit>()
        val delegate = FakeClient()
        val hints = mutableListOf<Pair<PreCaptureContext, PreCaptureHint>>()
        val client = wrapper(
            delegate = delegate,
            hook = { found },
            onHint = { context, hint -> hints += context to hint; delivered.complete(Unit) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )

        val result = client.startVideoStream()
        withTimeout(5_000) { delivered.await() }

        assertSame(delegate.videoFailure, result.exceptionOrNull())
        assertEquals(1, delegate.videoCalls)
        assertEquals(listOf<Pair<PreCaptureContext, PreCaptureHint>>(PreCaptureContext(CaptureAction.VIDEO_STREAM, null) to found), hints)
    }

    @Test
    fun otherCallsAreDelegatedUnchanged() = runTest {
        val delegate = FakeClient()
        var hookCalls = 0
        val client = wrapper(delegate = delegate, hook = { hookCalls++; found }, scope = backgroundScope)

        assertTrue(client.connect().isSuccess)
        client.disconnect()

        assertEquals(1, delegate.connectCalls)
        assertEquals(1, delegate.disconnectCalls)
        assertSame(delegate.state, client.state)
        assertEquals(0, hookCalls)
    }

    @Test
    fun requestHintReturnsStructuredFacts() = runTest {
        val client = wrapper(hook = { found }, scope = backgroundScope)

        val hint = client.requestHint(CaptureAction.PHOTO)

        assertEquals(found, hint)
        assertEquals(CaptureRule.RESTRICTED, (hint as PreCaptureHint.Found).rule)
    }

    // endregion

    // region Off by default

    @Test
    fun withoutAHookNothingIsLookedUpAndCaptureIsUnchanged() = runTest {
        val delegate = FakeClient()
        var locationCalls = 0
        var hintCalls = 0
        val client = wrapper(
            delegate = delegate,
            hook = null,
            locationProvider = { locationCalls++; null },
            onHint = { _, _ -> hintCalls++ },
            scope = backgroundScope,
        )

        assertSame(delegate.photo, client.capturePhoto().getOrThrow())
        client.startVideoStream()

        assertEquals(1, delegate.photoCalls)
        assertEquals(1, delegate.videoCalls)
        assertEquals(0, locationCalls)
        assertEquals(0, hintCalls)
    }

    @Test
    fun requestHintWithoutAHookReturnsNoInformation() = runTest {
        var locationCalls = 0
        val client = wrapper(hook = null, locationProvider = { locationCalls++; null }, scope = backgroundScope)

        assertSame(PreCaptureHint.NoInformation, client.requestHint(CaptureAction.VIDEO_STREAM))
        assertEquals(0, locationCalls)
    }

    // endregion

    // region Location

    @Test
    fun locationProviderIsCalledFreshForEveryLookup() = runTest {
        var calls = 0
        val seen = mutableListOf<CaptureLocation?>()
        val client = wrapper(
            hook = { context -> seen += context.location; PreCaptureHint.NoInformation },
            locationProvider = { calls++; CaptureLocation(calls.toDouble(), 0.0) },
            scope = backgroundScope,
        )

        client.requestHint(CaptureAction.PHOTO)
        client.requestHint(CaptureAction.PHOTO)

        assertEquals(listOf<CaptureLocation?>(CaptureLocation(1.0, 0.0), CaptureLocation(2.0, 0.0)), seen)
    }

    @Test
    fun aMissingLocationIsPassedToTheHookAsNull() = runTest {
        var seen: PreCaptureContext? = null
        val client = wrapper(
            hook = { context -> seen = context; PreCaptureHint.NoInformation },
            locationProvider = { null },
            scope = backgroundScope,
        )

        client.requestHint(CaptureAction.PHOTO)

        assertEquals(PreCaptureContext(CaptureAction.PHOTO, null), seen)
    }

    @Test
    fun aFailingLocationProviderReportsNoInformationWithoutCallingTheHook() = runBlocking {
        val delivered = CompletableDeferred<Unit>()
        var hookCalls = 0
        val hints = mutableListOf<PreCaptureHint>()
        val client = wrapper(
            hook = { hookCalls++; found },
            locationProvider = { throw IllegalStateException("location unavailable") },
            onHint = { _, hint -> hints += hint; delivered.complete(Unit) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )

        assertSame(PreCaptureHint.NoInformation, client.requestHint(CaptureAction.PHOTO))
        client.capturePhoto()
        withTimeout(5_000) { delivered.await() }

        assertEquals(0, hookCalls)
        assertEquals(listOf<PreCaptureHint>(PreCaptureHint.NoInformation), hints)
    }

    @Test
    fun aSlowLocationProviderIsCoveredByTheSameTimeout() = runBlocking {
        var hookCalls = 0
        val hints = mutableListOf<PreCaptureHint>()
        val done = CompletableDeferred<Unit>()
        val client = wrapper(
            hook = { hookCalls++; found },
            locationProvider = { delay(10_000); CaptureLocation(0.0, 0.0) },
            onHint = { _, hint -> hints += hint; done.complete(Unit) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            hintTimeoutMs = 100,
        )

        client.capturePhoto()
        withTimeout(5_000) { done.await() }

        assertEquals(listOf<PreCaptureHint>(PreCaptureHint.NoInformation), hints)
        assertSame(PreCaptureHint.NoInformation, client.requestHint(CaptureAction.PHOTO))
        assertEquals(0, hookCalls)
    }

    @Test
    fun theLocationProviderAndTheHookShareOneTimeoutBudget() = runBlocking {
        val client = wrapper(
            hook = { delay(400); found },
            locationProvider = { delay(400); CaptureLocation(0.0, 0.0) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            hintTimeoutMs = 600,
        )

        // Each step alone fits in 600 ms, together they do not.
        assertSame(PreCaptureHint.NoInformation, client.requestHint(CaptureAction.PHOTO))
    }

    // endregion

    // region Failures and timeouts

    @Test
    fun aFailingHookReportsNoInformation() = runTest {
        val client = wrapper(hook = { throw IllegalStateException("source down") }, scope = backgroundScope)

        assertSame(PreCaptureHint.NoInformation, client.requestHint(CaptureAction.PHOTO))
    }

    @Test
    fun aSlowHookTimesOutToNoInformation() = runBlocking {
        val client = wrapper(
            hook = { delay(10_000); found },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            hintTimeoutMs = 100,
        )

        assertSame(PreCaptureHint.NoInformation, client.requestHint(CaptureAction.PHOTO))
    }

    @Test
    fun aNonPositiveTimeoutReportsNoInformationWithoutLookingUp() = runTest {
        for (timeout in listOf(0L, -1L)) {
            var calls = 0
            val client = wrapper(
                hook = { calls++; found },
                locationProvider = { calls++; null },
                scope = backgroundScope,
                hintTimeoutMs = timeout,
            )

            assertSame(PreCaptureHint.NoInformation, client.requestHint(CaptureAction.PHOTO), "timeout $timeout")
            assertEquals(0, calls, "timeout $timeout")
        }
    }

    @Test
    fun aHooksOwnTimeoutStillCallsOnHintWithNoInformation() = runBlocking {
        val hints = mutableListOf<PreCaptureHint>()
        val done = CompletableDeferred<Unit>()
        val client = wrapper(
            hook = { withTimeout(10) { delay(10_000) }; found },
            onHint = { _, hint -> hints += hint; done.complete(Unit) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            hintTimeoutMs = 5_000,
        )

        client.capturePhoto()
        withTimeout(5_000) { done.await() }

        assertEquals(listOf<PreCaptureHint>(PreCaptureHint.NoInformation), hints)
    }

    @Test
    fun aHooksOwnTimeoutInRequestHintReturnsNoInformation() = runBlocking {
        val client = wrapper(
            hook = { withTimeout(10) { delay(10_000) }; found },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            hintTimeoutMs = 5_000,
        )

        assertSame(PreCaptureHint.NoInformation, client.requestHint(CaptureAction.PHOTO))
    }

    @Test
    fun aLocationProvidersOwnTimeoutBecomesNoInformation() = runTest {
        val client = wrapper(
            hook = { found },
            locationProvider = { withTimeout(10) { delay(10_000) }; null },
            scope = backgroundScope,
            hintTimeoutMs = 5_000,
        )

        assertSame(PreCaptureHint.NoInformation, client.requestHint(CaptureAction.PHOTO))
    }

    @Test
    fun cancelledWorkInsideTheHookBecomesNoInformation() = runBlocking {
        val download = CompletableDeferred<PreCaptureHint>().apply { cancel() }
        assertCancelledWorkBecomesNoInformation(hook = { download.await() })
    }

    @Test
    fun cancelledWorkInsideTheLocationProviderBecomesNoInformation() = runBlocking {
        val location = CompletableDeferred<CaptureLocation>().apply { cancel() }
        assertCancelledWorkBecomesNoInformation(hook = { found }, locationProvider = { location.await() })
    }

    private suspend fun assertCancelledWorkBecomesNoInformation(
        hook: PreCaptureHintHook,
        locationProvider: suspend () -> CaptureLocation? = { null },
    ) {
        val delivered = CompletableDeferred<PreCaptureHint>()
        val client = wrapper(
            hook = hook,
            locationProvider = locationProvider,
            onHint = { _, hint -> delivered.complete(hint) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )

        client.capturePhoto()

        assertSame(PreCaptureHint.NoInformation, withTimeout(5_000) { delivered.await() })
        assertSame(PreCaptureHint.NoInformation, client.requestHint(CaptureAction.PHOTO))
    }

    @Test
    fun requestHintRethrowsWhenItsOwnCallerTimesOut() = runBlocking {
        val hookStarted = CompletableDeferred<Unit>()
        val client = wrapper(
            hook = { hookStarted.complete(Unit); delay(10_000); found },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            hintTimeoutMs = 20_000,
        )

        assertFailsWith<TimeoutCancellationException> {
            withTimeout(200) { client.requestHint(CaptureAction.PHOTO) }
        }
        assertTrue(hookStarted.isCompleted)
    }

    @Test
    fun requestHintRethrowsAnInternalTimeoutWhenItsOwnCallerIsCancelled() = runBlocking {
        val client = wrapper(
            // The hook fails with a timeout error at about the same moment the caller's own timeout fires.
            hook = {
                delay(200)
                withTimeout(1) { delay(10_000) }
                found
            },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            hintTimeoutMs = 5_000,
        )

        assertFailsWith<TimeoutCancellationException> {
            withTimeout(200) { client.requestHint(CaptureAction.PHOTO) }
        }
        Unit
    }

    @Test
    fun cancellingTheScopeEndsTheLookupWithoutCallingOnHint() = runBlocking {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Default)
        val hookStarted = CompletableDeferred<Unit>()
        val hookCancelled = CompletableDeferred<Unit>()
        var hintCalls = 0
        val client = wrapper(
            hook = {
                hookStarted.complete(Unit)
                try {
                    delay(10_000)
                } catch (e: CancellationException) {
                    hookCancelled.complete(Unit)
                    throw e
                }
                found
            },
            onHint = { _, _ -> hintCalls++ },
            scope = scope,
            hintTimeoutMs = 20_000,
        )

        client.capturePhoto()
        withTimeout(5_000) { hookStarted.await() }
        scope.cancel()
        withTimeout(5_000) { hookCancelled.await() }
        delay(100)

        assertEquals(0, hintCalls)
        assertTrue(job.isCancelled)
    }

    @Test
    fun requestHintPropagatesCancellationOfItsCaller() = runBlocking {
        val hookStarted = CompletableDeferred<Unit>()
        val client = wrapper(
            hook = { hookStarted.complete(Unit); delay(10_000); found },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            hintTimeoutMs = 20_000,
        )
        var thrown: Throwable? = null
        val caller = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                client.requestHint(CaptureAction.PHOTO)
            } catch (e: Throwable) {
                thrown = e
                throw e
            }
        }
        withTimeout(5_000) { hookStarted.await() }

        caller.cancel()
        withTimeout(5_000) { caller.join() }

        assertIs<CancellationException>(thrown)
        assertTrue(caller.isCancelled)
    }

    @Test
    fun aThrowingOnHintDoesNotCrashTheScope() = runBlocking {
        val job = SupervisorJob()
        val secondHint = CompletableDeferred<Unit>()
        var calls = 0
        val client = wrapper(
            hook = { found },
            onHint = { _, _ ->
                calls++
                if (calls == 2) secondHint.complete(Unit)
                throw IllegalStateException("UI failed")
            },
            scope = CoroutineScope(job + Dispatchers.Default),
        )

        client.capturePhoto()
        client.startVideoStream()
        withTimeout(5_000) { secondHint.await() }

        assertEquals(2, calls)
        assertTrue(job.isActive)
    }

    // endregion

    // region Never delays capture

    @Test
    fun aBlockingHookDoesNotDelayCaptureWhenTheScopeRunsImmediately() = runBlocking {
        val immediate = ImmediateDispatcher()
        val scope = CoroutineScope(SupervisorJob() + immediate)
        val release = CompletableDeferred<Unit>()
        val hookStarted = CompletableDeferred<Unit>()
        var hookFinished = false
        val delegate = FakeClient()
        val client = wrapper(
            delegate = delegate,
            hook = {
                hookStarted.complete(Unit)
                // Blocks the thread the lookup runs on until the test releases it.
                runBlocking { release.await() }
                hookFinished = true
                found
            },
            scope = scope,
            hintTimeoutMs = 20_000,
        )

        try {
            val capture = async(immediate, start = CoroutineStart.UNDISPATCHED) { client.capturePhoto() }
            val result = withTimeout(5_000) { capture.await() }

            assertSame(delegate.photo, result.getOrThrow())
            withTimeout(5_000) { hookStarted.await() }
            assertFalse(hookFinished)
        } finally {
            release.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun aBlockingHookDoesNotDelayCapturePhotoItself() = runBlocking {
        // Even if the lookup ran inline, capturePhoto must not wait for the hint result.
        val release = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val client = wrapper(
            hook = { release.await(); found },
            scope = scope,
            hintTimeoutMs = 20_000,
        )

        try {
            val result = withTimeout(5_000) { client.capturePhoto() }
            assertTrue(result.isSuccess)
        } finally {
            release.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun theLookupRunsOnTheHintDispatcherAndOnHintRunsInTheScope() = runBlocking {
        val hintDispatcher = TrackingDispatcher()
        val scopeDispatcher = TrackingDispatcher()
        val lookupsOnHintDispatcher = mutableListOf<Boolean>()
        val onHintInScope = CompletableDeferred<Boolean>()
        val client = wrapper(
            hook = { lookupsOnHintDispatcher += hintDispatcher.isRunning; found },
            onHint = { _, _ -> onHintInScope.complete(scopeDispatcher.isRunning) },
            scope = CoroutineScope(SupervisorJob() + scopeDispatcher),
            hintDispatcher = hintDispatcher,
        )

        client.capturePhoto()
        assertTrue(withTimeout(5_000) { onHintInScope.await() }, "onHint did not run in scope")
        client.requestHint(CaptureAction.PHOTO)

        assertEquals(listOf(true, true), lookupsOnHintDispatcher)
    }

    // endregion

    private fun wrapper(
        delegate: GlassesClient = FakeClient(),
        hook: PreCaptureHintHook?,
        locationProvider: suspend () -> CaptureLocation? = { null },
        onHint: (PreCaptureContext, PreCaptureHint) -> Unit = { _, _ -> },
        scope: CoroutineScope,
        hintTimeoutMs: Long = 2_000,
        hintDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ) = PreCaptureHintGlassesClient(
        delegate = delegate,
        hook = hook,
        locationProvider = locationProvider,
        onHint = onHint,
        scope = scope,
        hintTimeoutMs = hintTimeoutMs,
        hintDispatcher = hintDispatcher,
    )

    /** Runs dispatched work inline on the caller thread, the hardest case for a blocking hook. */
    private class ImmediateDispatcher : CoroutineDispatcher() {
        override fun isDispatchNeeded(context: CoroutineContext): Boolean = false
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
    }

    /** Runs one block at a time and knows whether it is running one. */
    private class TrackingDispatcher : CoroutineDispatcher() {
        private val delegate = Dispatchers.Default.limitedParallelism(1)
        var isRunning = false
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) = delegate.dispatch(
            context,
            Runnable {
                isRunning = true
                try {
                    block.run()
                } finally {
                    isRunning = false
                }
            },
        )
    }

    private class FakeClient : GlassesClient {
        val photo = CapturedImage(jpegBytes = byteArrayOf(1, 2, 3), sourceModel = GlassesModel.SIMULATOR)
        val videoFailure = GlassesError.Unsupported("video")
        var photoCalls = 0
        var videoCalls = 0
        var connectCalls = 0
        var disconnectCalls = 0

        override val model: GlassesModel = GlassesModel.SIMULATOR
        override val capabilities: DeviceCapabilities = DeviceCapabilities()
        override val state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
        override val events: Flow<GlassesEvent> = emptyFlow()

        override suspend fun connect(): Result<Unit> {
            connectCalls++
            return Result.success(Unit)
        }

        override suspend fun disconnect() {
            disconnectCalls++
        }

        override suspend fun capturePhoto(options: CaptureOptions): Result<CapturedImage> {
            photoCalls++
            return Result.success(photo)
        }

        override suspend fun startVideoStream(options: VideoStreamOptions): Result<VideoStreamSession> {
            videoCalls++
            return Result.failure(videoFailure)
        }

        override suspend fun display(text: String, options: DisplayOptions): Result<Unit> =
            Result.failure(GlassesError.Unsupported("display"))

        override suspend fun playAudio(source: AudioSource, options: PlayAudioOptions): Result<Unit> =
            Result.failure(GlassesError.Unsupported("audio"))

        override suspend fun startMicrophone(options: MicrophoneOptions): Result<MicrophoneSession> =
            Result.failure(GlassesError.Unsupported("microphone"))
    }
}
