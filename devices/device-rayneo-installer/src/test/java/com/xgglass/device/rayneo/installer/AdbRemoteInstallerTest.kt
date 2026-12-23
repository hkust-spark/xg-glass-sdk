package com.xgglass.device.rayneo.installer

import com.tananaev.adblib.AdbBase64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AdbRemoteInstallerTest {
    @get:Rule
    val keys = TemporaryFolder()

    private val servers = mutableListOf<FakeAdbd>()

    @After
    fun stopServers() = servers.forEach(FakeAdbd::close)

    @Test(timeout = 20_000)
    fun newPhoneOffersItsKeyInstallsAndRemovesThePushedApk() = runBlocking<Unit> {
        val glasses = FakeAdbd(knowsPhone = false).also(servers::add)

        val output = install(glasses, fileName = "it's \$HOME.apk")

        assertTrue(output.contains("Success"))
        assertTrue(glasses.publicKeyOffered)
        val path = "'/data/local/tmp/it'\\''s \$HOME.apk'"
        assertEquals(
            listOf("sync:", "shell:pm install -r $path", "shell:rm -f $path"),
            glasses.services.toList(),
        )
        assertEquals(APK.toList(), glasses.receivedFile.toByteArray().toList())
    }

    @Test(timeout = 20_000)
    fun knownPhoneConnectsWithoutAPrompt() = runBlocking<Unit> {
        val glasses = FakeAdbd(knowsPhone = true).also(servers::add)

        assertTrue(install(glasses).contains("Success"))

        assertEquals(1, glasses.connections)
        assertTrue(!glasses.publicKeyOffered)
    }

    @Test(timeout = 20_000)
    fun cancellationEndsAnInstallThatNeverAnswers() = runBlocking<Unit> {
        val glasses = FakeAdbd(knowsPhone = true, goesSilentOnInstall = true).also(servers::add)
        val installing = launch(Dispatchers.IO) { install(glasses) }
        withContext(Dispatchers.IO) { glasses.installRequested.await() }

        withTimeout(5_000) { installing.cancelAndJoin() }

        assertTrue(glasses.disconnected.await(5, TimeUnit.SECONDS), "the socket must be closed")
        assertEquals("pm install", glasses.services.last().removePrefix("shell:").take(10))
    }

    private suspend fun install(glasses: FakeAdbd, fileName: String? = null): String =
        AdbRemoteInstaller(
            keyDir = keys.root,
            connectTimeoutMs = 5_000,
            port = glasses.port,
            base64 = AdbBase64 { Base64.getEncoder().encodeToString(it) },
            log = {},
        ).pushAndInstall(
            host = InetAddress.getLoopbackAddress().hostAddress!!,
            input = ByteArrayInputStream(APK),
            totalBytes = APK.size.toLong(),
            remoteDir = "/data/local/tmp",
            preferredRemoteFileName = fileName,
        )

    /** The part of adbd's protocol that an install needs. */
    private class FakeAdbd(
        private val knowsPhone: Boolean,
        private val goesSilentOnInstall: Boolean = false,
    ) : AutoCloseable {
        private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val port: Int = server.localPort
        val services: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val receivedFile = java.io.ByteArrayOutputStream()
        val installRequested = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        private var silent = false

        @Volatile
        var publicKeyOffered = false

        @Volatile
        var connections = 0

        init {
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val socket = server.accept()
                        connections += 1
                        thread(isDaemon = true) {
                            runCatching { serve(socket) }
                            disconnected.countDown()
                        }
                    }
                }
            }
        }

        private fun serve(socket: Socket) {
            val input = DataInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            while (true) {
                val header = ByteArray(24).also(input::readFully)
                val fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val command = fields.int
                val arg0 = fields.int
                val arg1 = fields.int
                val data = ByteArray(fields.int).also(input::readFully)
                if (silent) continue
                when (command) {
                    CNXN -> output.send(AUTH, AUTH_TOKEN, 0, ByteArray(20) { 7 })
                    AUTH -> when {
                        arg0 == AUTH_PUBLIC_KEY -> {
                            publicKeyOffered = true
                            output.sendBanner()
                        }
                        knowsPhone -> output.sendBanner()
                        else -> output.send(AUTH, AUTH_TOKEN, 0, ByteArray(20) { 9 })
                    }
                    OPEN -> onOpen(output, clientId = arg0, service = data.decodeToString().trimEnd('\u0000'))
                    WRTE -> {
                        output.send(OKAY, arg1, arg0)
                        when (data.decodeToString(0, 4)) {
                            "DATA" -> receivedFile.write(data, 8, data.size - 8)
                            "DONE" -> output.send(WRTE, arg1, arg0, "OKAY".toByteArray() + ByteArray(4))
                        }
                    }
                }
            }
        }

        private fun onOpen(output: OutputStream, clientId: Int, service: String) {
            services += service
            val id = services.size
            // Network latency: adblib only starts waiting for this reply after it has sent the
            // request, and misses a reply that is faster than that.
            Thread.sleep(50)
            output.send(OKAY, id, clientId)
            if (service.startsWith("shell:pm install")) {
                silent = goesSilentOnInstall
                installRequested.countDown()
                if (silent) return
                output.send(WRTE, id, clientId, "Success\n".toByteArray())
                // The client reads the output only after it has seen it; give it time to do so.
                Thread.sleep(200)
            }
            if (service.startsWith("shell:")) output.send(CLSE, id, clientId)
        }

        private fun OutputStream.sendBanner() = send(CNXN, 0x01000000, 4096, "device::\u0000".toByteArray())

        private fun OutputStream.send(command: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)) {
            val message = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(command).putInt(arg0).putInt(arg1).putInt(data.size)
                .putInt(data.sumOf { it.toInt() and 0xFF })
                .putInt(command.inv())
                .put(data)
            write(message.array())
            flush()
        }

        override fun close() = server.close()
    }

    private companion object {
        val APK = ByteArray(10_000) { it.toByte() }

        const val CNXN = 0x4e584e43
        const val AUTH = 0x48545541
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val CLSE = 0x45534c43
        const val WRTE = 0x45545257
        const val AUTH_TOKEN = 1
        const val AUTH_PUBLIC_KEY = 3
    }
}
