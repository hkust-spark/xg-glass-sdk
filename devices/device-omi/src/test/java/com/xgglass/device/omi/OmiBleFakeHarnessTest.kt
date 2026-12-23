package com.xgglass.device.omi

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothProfile
import com.xgglass.core.AudioEncoding
import com.xgglass.core.GlassesError
import com.xgglass.core.MicrophoneOptions
import com.xgglass.core.CaptureOptions
import com.xgglass.core.ConnectionState
import com.xgglass.core.GlassesEvent
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Test

class OmiBleFakeHarnessTest {

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test(timeout = 10_000)
    fun happyConnectWithButtonServiceSerializesButtonCccdBeforeTimeSync() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)

        val result = connectThroughServices(client, fake, withButtonService = true)

        assertTrue(result.isSuccess)
        assertEquals(ConnectionState.Connected, client.state.value)
        val buttonWrite = fake.awaitDescriptorWrite(OmiGlassesClient.BUTTON_TRIGGER_UUID)
        assertFalse(fake.hasCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID))

        fake.ackDescriptorWrite(OmiGlassesClient.BUTTON_TRIGGER_UUID)
        val timeSyncWrite = fake.awaitCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        fake.ackCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)

        val ops = fake.recordedOps()
        assertTrue(ops.indexOf(buttonWrite) < ops.indexOf(timeSyncWrite))
        assertTrue(client.capabilities.supportsTapEvents)
    }

    @Test(timeout = 10_000)
    fun connectWithoutButtonServiceLeavesTapCapabilityFalseAndStillTimeSyncs() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)

        val result = connectThroughServices(client, fake, withButtonService = false)

        assertTrue(result.isSuccess)
        assertEquals(ConnectionState.Connected, client.state.value)
        fake.awaitCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        fake.ackCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        assertFalse(client.capabilities.supportsTapEvents)
        assertFalse(fake.hasDescriptorWrite(OmiGlassesClient.BUTTON_TRIGGER_UUID))
    }

    @Test(timeout = 10_000)
    fun connectWithoutBatteryServiceLeavesBatteryCapabilityFalse() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)

        val result = connectThroughServices(client, fake, withButtonService = false, withBatteryService = false)

        assertTrue(result.isSuccess)
        fake.awaitCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        fake.ackCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        assertFalse(client.capabilities.supportsBatteryEvents)
        assertFalse(fake.hasDescriptorWrite(OmiGlassesClient.BATTERY_LEVEL_UUID))
    }

    @Test(timeout = 10_000)
    fun batteryReadAndNotificationsEmitClampedBatteryEvents() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)

        val events = mutableListOf<GlassesEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            client.events.collect { event ->
                if (event is GlassesEvent.BatteryLevel) {
                    events.add(event)
                }
            }
        }

        val result = connectThroughServices(client, fake, withButtonService = false, withBatteryService = true)

        assertTrue(result.isSuccess)
        assertTrue(client.capabilities.supportsBatteryEvents)
        fake.awaitDescriptorWrite(OmiGlassesClient.BATTERY_LEVEL_UUID)
        fake.ackDescriptorWrite(OmiGlassesClient.BATTERY_LEVEL_UUID)
        fake.awaitCharacteristicRead(OmiGlassesClient.BATTERY_LEVEL_UUID)
        fake.ackCharacteristicRead(OmiGlassesClient.BATTERY_LEVEL_UUID, byteArrayOf(88.toByte()))
        eventually { if (events.size >= 1) events else null }

        fake.notifyCharacteristic(OmiGlassesClient.BATTERY_LEVEL_UUID, byteArrayOf(0xFF.toByte()))
        eventually { if (events.size >= 2) events else null }

        assertEquals(
            listOf(GlassesEvent.BatteryLevel(88), GlassesEvent.BatteryLevel(100)),
            events.take(2),
        )
        fake.awaitCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        fake.ackCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        collector.cancelAndJoin()
    }

    @Test(timeout = 10_000)
    fun rejectedBatteryCccdRollsBackBatteryCapability() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        fake.rejectDescriptorWriteFor(OmiGlassesClient.BATTERY_LEVEL_UUID)

        val result = connectThroughServices(client, fake, withButtonService = false, withBatteryService = true)

        assertTrue(result.isSuccess)
        fake.awaitDescriptorWrite(OmiGlassesClient.BATTERY_LEVEL_UUID)
        fake.awaitCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        fake.ackCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        assertFalse(client.capabilities.supportsBatteryEvents)
    }

    @Test(timeout = 10_000)
    fun buttonNotificationsEmitTapAndLongPressButIgnoreCodeFive() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectAndEnableButtons(client, fake)

        val events = mutableListOf<GlassesEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            client.events.collect { event ->
                if (event !is GlassesEvent.Log) {
                    events.add(event)
                }
            }
        }

        fake.notifyCharacteristic(OmiGlassesClient.BUTTON_TRIGGER_UUID, buttonPacket(1))
        fake.notifyCharacteristic(OmiGlassesClient.BUTTON_TRIGGER_UUID, buttonPacket(2))
        fake.notifyCharacteristic(OmiGlassesClient.BUTTON_TRIGGER_UUID, buttonPacket(3))
        eventually { if (events.size >= 3) events else null }

        assertEquals(
            listOf(GlassesEvent.Tap(1), GlassesEvent.Tap(2), GlassesEvent.LongPress),
            events.take(3),
        )

        fake.notifyCharacteristic(OmiGlassesClient.BUTTON_TRIGGER_UUID, buttonPacket(5))
        val fourth = withTimeoutOrNull(100) {
            while (events.size < 4) {
                yield()
                delay(1)
            }
            events[3]
        }
        assertNull(fourth)
        collector.cancelAndJoin()
    }

    @Test(timeout = 10_000)
    fun capturePhotoWaitsBehindUnackedButtonCccdThenReceivesChunkedJpeg() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = true)
        fake.awaitDescriptorWrite(OmiGlassesClient.BUTTON_TRIGGER_UUID)

        val capture = async {
            client.capturePhoto(CaptureOptions(timeoutMs = 5_000))
        }
        repeat(10) {
            yield()
        }
        assertFalse(capture.isCompleted)
        assertFalse(fake.hasDescriptorWrite(OmiGlassesClient.PHOTO_DATA_UUID))

        fake.ackDescriptorWrite(OmiGlassesClient.BUTTON_TRIGGER_UUID)
        fake.awaitCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        fake.ackCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        fake.awaitDescriptorWrite(OmiGlassesClient.PHOTO_DATA_UUID)
        fake.ackDescriptorWrite(OmiGlassesClient.PHOTO_DATA_UUID)
        fake.awaitCharacteristicWrite(OmiGlassesClient.PHOTO_CONTROL_UUID)
        fake.ackCharacteristicWrite(OmiGlassesClient.PHOTO_CONTROL_UUID)

        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        fake.notifyCharacteristic(
            OmiGlassesClient.PHOTO_DATA_UUID,
            byteArrayOf(0x00, 0x00) + jpeg,
        )
        fake.notifyCharacteristic(
            OmiGlassesClient.PHOTO_DATA_UUID,
            byteArrayOf(0xFF.toByte(), 0xFF.toByte()),
        )

        val captured = capture.await().getOrThrow()
        assertContentEquals(jpeg, captured.jpegBytes)
    }

    @Test(timeout = 10_000)
    fun rejectedButtonCccdRollsBackTapCapability() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        fake.rejectDescriptorWriteFor(OmiGlassesClient.BUTTON_TRIGGER_UUID)

        val result = connectThroughServices(client, fake, withButtonService = true)

        assertTrue(result.isSuccess)
        fake.awaitDescriptorWrite(OmiGlassesClient.BUTTON_TRIGGER_UUID)
        fake.awaitCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        fake.ackCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        assertFalse(client.capabilities.supportsTapEvents)
    }

    @Test(timeout = 10_000)
    fun disconnectResetsStateAndCapabilities() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectAndEnableButtons(client, fake)

        assertTrue(client.capabilities.canCapturePhoto)
        assertTrue(client.capabilities.supportsTapEvents)

        fake.connectionStateChange(
            status = BluetoothGatt.GATT_SUCCESS,
            newState = BluetoothProfile.STATE_DISCONNECTED,
        )

        assertEquals(ConnectionState.Disconnected, client.state.value)
        assertFalse(client.capabilities.canCapturePhoto)
        assertFalse(client.capabilities.supportsTapEvents)
    }

    @Test(timeout = 10_000)
    fun microphoneWaitsForTimeSyncCodecReadAndRemoteCccdAcknowledgment() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false)
        fake.awaitCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        val microphone = async(start = CoroutineStart.UNDISPATCHED) { client.startMicrophone(MicrophoneOptions()) }
        assertFalse(microphone.isCompleted)
        assertFalse(fake.recordedOps().any { it is FakeOmiBlePeripheral.CharacteristicRead })
        fake.ackCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        fake.awaitCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID)
        assertFalse(microphone.isCompleted)
        assertFalse(fake.hasDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID))
        fake.ackCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID, byteArrayOf(1))
        fake.awaitDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID)
        assertFalse(microphone.isCompleted)
        fake.ackDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID)
        val session = microphone.await().getOrThrow()
        assertEquals(AudioEncoding.PCM_S8, session.format.encoding)
        assertEquals(16_000, session.format.sampleRateHz)
        val audio = async(start = CoroutineStart.UNDISPATCHED) { session.audio.first() }
        val payload = byteArrayOf(4, 5, 6)
        fake.notifyCharacteristic(OmiGlassesClient.AUDIO_DATA_UUID, byteArrayOf(0, 0, 0) + payload)
        assertContentEquals(payload, audio.await().bytes)
        assertTrue(client.startMicrophone(MicrophoneOptions()).exceptionOrNull() is GlassesError.Busy)
        client.disconnect()
    }

    @Test(timeout = 10_000)
    fun failedAudioCccdCallbackReturnsFailureInsteadOfLiveSession() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false)
        val microphone = async { client.startMicrophone(MicrophoneOptions()) }
        fake.awaitCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID)
        fake.ackCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID, byteArrayOf(21))
        fake.awaitDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID)
        fake.ackDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID, BluetoothGatt.GATT_FAILURE)
        assertTrue(microphone.await().exceptionOrNull() is GlassesError.Transport)
        client.disconnect()
    }

    @Test(timeout = 10_000)
    fun rejectedAudioCccdEnqueueReturnsFailure() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false)
        fake.rejectDescriptorWriteFor(OmiGlassesClient.AUDIO_DATA_UUID)
        val microphone = async { client.startMicrophone(MicrophoneOptions()) }
        fake.awaitCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID)
        fake.ackCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID, byteArrayOf(20))
        assertTrue(microphone.await().exceptionOrNull() is GlassesError.Transport)
        client.disconnect()
    }

    @Test(timeout = 10_000)
    fun unknownCodecAndMissingCodecDoNotSubscribeOrClaimOpus() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false)
        val microphone = async { client.startMicrophone(MicrophoneOptions()) }
        fake.awaitCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID)
        fake.ackCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID, byteArrayOf(99))
        assertTrue(microphone.await().exceptionOrNull() is GlassesError.Unsupported)
        assertFalse(fake.hasDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID))
        client.disconnect()
        val missingCodecFake = FakeOmiBlePeripheral()
        val missingCodecClient = OmiGlassesClient(missingCodecFake.context)
        connectThroughServices(missingCodecClient, missingCodecFake, withButtonService = false, withTimeSyncService = false, withAudioCodec = false)
        assertTrue(missingCodecClient.startMicrophone(MicrophoneOptions()).exceptionOrNull() is GlassesError.Unsupported)
        missingCodecClient.disconnect()
    }

    @Test(timeout = 10_000)
    fun missingAudioCccdDoesNotReturnSuccess() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false, withAudioCccd = false)
        val microphone = async { client.startMicrophone(MicrophoneOptions()) }
        fake.awaitCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID)
        fake.ackCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID, byteArrayOf(0))
        assertTrue(microphone.await().exceptionOrNull() is GlassesError.Unsupported)
        client.disconnect()
    }

    @Test(timeout = 10_000)
    fun timedOutCodecReadInvalidatesLinkAndLateCallbackCannotStartAudio() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context, OmiGlassesClient.OmiOptions(gattOperationTimeoutMs = 100))
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false)
        val microphone = async { client.startMicrophone(MicrophoneOptions()) }
        fake.awaitCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID)
        assertTrue(microphone.await().exceptionOrNull() is GlassesError.Timeout)
        assertEquals(ConnectionState.Disconnected, client.state.value)
        fake.ackCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID, byteArrayOf(20))
        assertFalse(fake.hasDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID))
        assertTrue(client.startMicrophone(MicrophoneOptions()).exceptionOrNull() is GlassesError.NotConnected)
    }

    @Test(timeout = 10_000)
    fun disconnectFailsPendingCodecReadPromptly() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false)
        val microphone = async { client.startMicrophone(MicrophoneOptions()) }
        fake.awaitCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID)
        fake.connectionStateChange(newState = BluetoothProfile.STATE_DISCONNECTED)
        assertTrue(withTimeout(500) { microphone.await() }.exceptionOrNull() is GlassesError.NotConnected)
    }

    @Test(timeout = 10_000)
    fun codecReadFailureNeverProducesAudioSession() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false)
        val microphone = async { client.startMicrophone(MicrophoneOptions()) }
        fake.awaitCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID)
        fake.ackCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID, byteArrayOf(20), BluetoothGatt.GATT_FAILURE)
        assertTrue(microphone.await().exceptionOrNull() is GlassesError.Transport)
        assertFalse(fake.hasDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID))
        client.disconnect()
    }

    @Test(timeout = 10_000)
    fun stopWaitsForUnsubscribeBeforeAllowingAnotherMicrophone() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false)
        val first = async { client.startMicrophone(MicrophoneOptions()) }
        fake.awaitCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID)
        fake.ackCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID, byteArrayOf(21))
        fake.awaitDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID)
        fake.ackDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID)
        val session = first.await().getOrThrow()
        assertEquals(AudioEncoding.OPUS, session.format.encoding)
        val eos = async(start = CoroutineStart.UNDISPATCHED) { session.audio.first { it.endOfStream } }
        val stopped = async(start = CoroutineStart.UNDISPATCHED) { session.stop() }
        eventually {
            fake.recordedOps().filterIsInstance<FakeOmiBlePeripheral.DescriptorWrite>()
                .takeIf { writes -> writes.size == 2 }
        }
        val second = async(start = CoroutineStart.UNDISPATCHED) { client.startMicrophone(MicrophoneOptions()) }
        assertFalse(stopped.isCompleted)
        assertFalse(second.isCompleted)
        assertEquals(1, fake.recordedOps().filterIsInstance<FakeOmiBlePeripheral.CharacteristicRead>().size)
        fake.ackDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID)
        stopped.await()
        assertTrue(eos.await().endOfStream)
        eventually {
            fake.recordedOps().filterIsInstance<FakeOmiBlePeripheral.CharacteristicRead>().takeIf { it.size == 2 }
        }
        fake.ackCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID, byteArrayOf(0))
        eventually {
            fake.recordedOps().filterIsInstance<FakeOmiBlePeripheral.DescriptorWrite>().takeIf { it.size == 3 }
        }
        fake.ackDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID)
        assertEquals(AudioEncoding.PCM_S16_LE, second.await().getOrThrow().format.encoding)
        client.disconnect()
    }

    @Test(timeout = 10_000)
    fun lateServiceDiscoveryCannotResurrectDisconnectedClient() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false)
        client.disconnect()
        fake.servicesDiscovered(withButtonService = true)
        fake.mtuChanged()
        assertEquals(ConnectionState.Disconnected, client.state.value)
        assertFalse(client.capabilities.canCapturePhoto)
        assertFalse(client.capabilities.supportsTapEvents)
        assertTrue(client.startMicrophone(MicrophoneOptions()).exceptionOrNull() is GlassesError.NotConnected)
    }

    @Test(timeout = 10_000)
    fun disconnectAfterDiscoveryBeforeConnectResumesCannotPublishConnected() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        val connected = async { client.connect() }
        fake.awaitScanStarted()
        fake.deliverScanResult()
        fake.awaitGattCallback()
        fake.connectionStateChange()
        fake.mtuChanged()
        fake.servicesDiscovered(withButtonService = false, withTimeSyncService = false)

        // The connect continuation must return to this runBlocking event loop. Disconnect
        // without yielding first, after discovery succeeded but before final publication.
        client.disconnect()

        assertTrue(connected.await().exceptionOrNull() is GlassesError.NotConnected)
        assertEquals(ConnectionState.Disconnected, client.state.value)
    }

    @Test(timeout = 10_000)
    fun disconnectWhileScanningEndsConnectAndIgnoresALateScanResult() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        val connected = async { client.connect() }
        fake.awaitScanStarted()

        client.disconnect()
        fake.deliverScanResult()

        assertSame(GlassesError.NotConnected, withTimeout(1_000) { connected.await() }.exceptionOrNull())
        assertEquals(ConnectionState.Disconnected, client.state.value)
    }

    @Test(timeout = 10_000)
    fun disconnectDuringGattSetupEndsConnectAndClosesTheLink() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        val connected = async { client.connect() }
        fake.awaitScanStarted()
        fake.deliverScanResult()
        fake.awaitGattCallback()

        client.disconnect()

        assertSame(GlassesError.NotConnected, withTimeout(1_000) { connected.await() }.exceptionOrNull())
        assertEquals(ConnectionState.Disconnected, client.state.value)
        verify { fake.gatt.close() }
    }

    @Test(timeout = 10_000)
    fun failedServiceDiscoveryClosesTheLink() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        val connected = async { client.connect() }
        fake.awaitScanStarted()
        fake.deliverScanResult()
        fake.awaitGattCallback()
        fake.connectionStateChange()
        fake.mtuChanged()

        fake.servicesDiscovered(withButtonService = false, status = 129)

        assertTrue(connected.await().exceptionOrNull() is GlassesError.Transport)
        verify { fake.gatt.close() }
    }

    @Test(timeout = 10_000)
    fun photoWithALostChunkFailsInsteadOfReturningACorruptImage() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false)
        val capture = async { client.capturePhoto(CaptureOptions(timeoutMs = 5_000)) }
        fake.awaitDescriptorWrite(OmiGlassesClient.PHOTO_DATA_UUID)
        fake.ackDescriptorWrite(OmiGlassesClient.PHOTO_DATA_UUID)
        fake.awaitCharacteristicWrite(OmiGlassesClient.PHOTO_CONTROL_UUID)
        fake.ackCharacteristicWrite(OmiGlassesClient.PHOTO_CONTROL_UUID)
        val endOfPhoto = byteArrayOf(0xFF.toByte(), 0xFF.toByte())

        // A leftover end marker with no data is not a photo.
        fake.notifyCharacteristic(OmiGlassesClient.PHOTO_DATA_UUID, endOfPhoto)
        yield()
        assertFalse(capture.isCompleted)

        fake.notifyCharacteristic(OmiGlassesClient.PHOTO_DATA_UUID, byteArrayOf(0, 0, 0xFF.toByte(), 0xD8.toByte()))
        fake.notifyCharacteristic(OmiGlassesClient.PHOTO_DATA_UUID, byteArrayOf(2, 0, 0xFF.toByte(), 0xD9.toByte()))
        fake.notifyCharacteristic(OmiGlassesClient.PHOTO_DATA_UUID, endOfPhoto)

        assertTrue(capture.await().exceptionOrNull() is GlassesError.Transport)
    }

    @Test(timeout = 10_000)
    fun stopInACancelledCoroutineTurnsTheMicrophoneOffAndKeepsTheLink() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false)
        val session = startMicrophone(client, fake)
        val recording = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                session.stop()
            }
        }

        recording.cancel()
        eventually {
            fake.recordedOps().filterIsInstance<FakeOmiBlePeripheral.DescriptorWrite>().takeIf { it.size == 2 }
        }
        fake.ackDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID)
        recording.join()

        assertEquals(ConnectionState.Connected, client.state.value)
        verify { fake.gatt.setCharacteristicNotification(any(), false) }
        client.disconnect()
    }

    @Test(timeout = 10_000)
    fun slowCollectorStillGetsTheEndOfStream() = runBlocking {
        val fake = FakeOmiBlePeripheral()
        val client = OmiGlassesClient(fake.context)
        connectThroughServices(client, fake, withButtonService = false, withTimeSyncService = false)
        val session = startMicrophone(client, fake)
        val gate = CompletableDeferred<Unit>()
        val last = async(start = CoroutineStart.UNDISPATCHED) {
            session.audio.first { chunk ->
                gate.await()
                chunk.endOfStream
            }
        }

        repeat(200) { fake.notifyCharacteristic(OmiGlassesClient.AUDIO_DATA_UUID, byteArrayOf(0, 0, 0, 1, 2)) }
        client.disconnect()
        gate.complete(Unit)

        assertTrue(withTimeout(2_000) { last.await() }.endOfStream)
    }

    private suspend fun startMicrophone(client: OmiGlassesClient, fake: FakeOmiBlePeripheral) = coroutineScope {
        val started = async { client.startMicrophone(MicrophoneOptions()) }
        fake.awaitCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID)
        fake.ackCharacteristicRead(OmiGlassesClient.AUDIO_CODEC_UUID, byteArrayOf(21))
        fake.awaitDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID)
        fake.ackDescriptorWrite(OmiGlassesClient.AUDIO_DATA_UUID)
        started.await().getOrThrow()
    }

    private suspend fun connectAndEnableButtons(
        client: OmiGlassesClient,
        fake: FakeOmiBlePeripheral,
    ) {
        val result = connectThroughServices(client, fake, withButtonService = true)
        assertTrue(result.isSuccess)
        fake.awaitDescriptorWrite(OmiGlassesClient.BUTTON_TRIGGER_UUID)
        fake.ackDescriptorWrite(OmiGlassesClient.BUTTON_TRIGGER_UUID)
        fake.awaitCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        fake.ackCharacteristicWrite(OmiGlassesClient.TIME_SYNC_WRITE_UUID)
        assertTrue(client.capabilities.supportsTapEvents)
    }

    private suspend fun connectThroughServices(
        client: OmiGlassesClient,
        fake: FakeOmiBlePeripheral,
        withButtonService: Boolean,
        withBatteryService: Boolean = false,
        withTimeSyncService: Boolean = true,
        withAudioCodec: Boolean = true,
        withAudioCccd: Boolean = true,
    ): Result<Unit> = coroutineScope {
        val connected = async { client.connect() }
        fake.awaitScanStarted()
        fake.deliverScanResult()
        fake.awaitGattCallback()
        fake.connectionStateChange()
        fake.mtuChanged()
        fake.servicesDiscovered(
            withButtonService = withButtonService,
            withBatteryService = withBatteryService,
            withTimeSyncService = withTimeSyncService,
            withAudioCodec = withAudioCodec,
            withAudioCccd = withAudioCccd,
        )
        val result = withTimeout(5_000) { connected.await() }
        result
    }

    private suspend fun <T : Any> eventually(block: () -> T?): T =
        withTimeout(5_000) {
            while (true) {
                val value = block()
                if (value != null) return@withTimeout value
                yield()
                delay(1)
            }
            error("unreachable")
        }

    private fun buttonPacket(code: Int): ByteArray = byteArrayOf(
        (code and 0xFF).toByte(),
        ((code ushr 8) and 0xFF).toByte(),
        ((code ushr 16) and 0xFF).toByte(),
        ((code ushr 24) and 0xFF).toByte(),
        0x00,
        0x00,
        0x00,
        0x00,
    )
}
