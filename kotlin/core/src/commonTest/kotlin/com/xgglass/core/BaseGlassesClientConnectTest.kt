package com.xgglass.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BaseGlassesClientConnectTest {
    @Test
    fun disconnectEndsAnInFlightConnect() = runTest {
        val client = SlowClient()
        val connecting = async(start = CoroutineStart.UNDISPATCHED) { client.connect() }
        assertEquals(ConnectionState.Connecting, client.state.value)

        client.disconnect()

        assertSame(GlassesError.NotConnected, connecting.await().exceptionOrNull())
        assertEquals(ConnectionState.Disconnected, client.state.value)
        assertTrue(client.connectWasCancelled)
    }

    @Test
    fun disconnectWinsEvenIfTheAdapterReportsTheCancellationAsAnError() = runTest {
        val client = SlowClient(mapCancellation = { GlassesError.Transport("link closed") })
        val connecting = async(start = CoroutineStart.UNDISPATCHED) { client.connect() }

        client.disconnect()

        assertSame(GlassesError.NotConnected, connecting.await().exceptionOrNull())
        assertEquals(ConnectionState.Disconnected, client.state.value)
    }

    @Test
    fun connectWorksAgainAfterAnAbortedAttempt() = runTest {
        val client = SlowClient()
        val first = async(start = CoroutineStart.UNDISPATCHED) { client.connect() }
        client.disconnect()
        first.await()

        client.ready.complete(Unit)

        assertTrue(client.connect().isSuccess)
        assertEquals(ConnectionState.Connected, client.state.value)
    }

    @Test
    fun cancellingTheCallerIsStillReportedAsCancellation() = runTest {
        val client = SlowClient()
        var thrown: Throwable? = null
        val connecting = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                client.connect()
            } catch (error: Throwable) {
                thrown = error
                throw error
            }
        }

        connecting.cancelAndJoin()

        assertIs<CancellationException>(thrown)
        assertEquals(ConnectionState.Disconnected, client.state.value)
    }

    @Test
    fun aFailedConnectReportsItsErrorAndLeavesTheCallerRunning() = runTest {
        val client = SlowClient()
        client.ready.completeExceptionally(GlassesError.Transport("no device"))

        val result = client.connect()

        assertIs<GlassesError.Transport>(result.exceptionOrNull())
        assertIs<ConnectionState.Error>(client.state.value)
        assertFalse(client.connectWasCancelled)
    }

    private class SlowClient(
        private val mapCancellation: (CancellationException) -> Exception = { it },
    ) : BaseGlassesClient(initialCapabilities = DeviceCapabilities()) {
        val ready = CompletableDeferred<Unit>()
        var connectWasCancelled = false

        override val model: GlassesModel = GlassesModel.SIMULATOR
        override val rethrowConnectCancellation: Boolean = true

        override suspend fun doConnect() {
            try {
                ready.await()
            } catch (error: CancellationException) {
                connectWasCancelled = true
                throw mapCancellation(error)
            }
        }

        override suspend fun disconnect() {
            abortConnect()
            _state.value = ConnectionState.Disconnected
        }

        override suspend fun capturePhoto(options: CaptureOptions): Result<CapturedImage> = unsupported()
        override suspend fun display(text: String, options: DisplayOptions): Result<Unit> = unsupported()
        override suspend fun playAudio(source: AudioSource, options: PlayAudioOptions): Result<Unit> = unsupported()
        override suspend fun startMicrophone(options: MicrophoneOptions): Result<MicrophoneSession> = unsupported()

        private fun <T> unsupported(): Result<T> = Result.failure(GlassesError.Unsupported("test"))
    }
}
