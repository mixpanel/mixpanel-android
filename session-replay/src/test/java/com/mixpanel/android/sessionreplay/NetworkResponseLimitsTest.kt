package com.mixpanel.android.sessionreplay

import com.mixpanel.android.sessionreplay.network.APIRequest
import com.mixpanel.android.sessionreplay.network.Network
import com.mixpanel.android.sessionreplay.network.RequestMethod
import com.mixpanel.android.sessionreplay.network.ResponseTooLargeException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread

class NetworkResponseLimitsTest {
    private companion object {
        const val DEADLINE_MS = 10_000L
    }

    private lateinit var server: ServerSocket
    private val network = Network()

    private class CountingZeroStream(private val totalBytes: Long) : InputStream() {
        var bytesServed = 0L
            private set

        override fun read(): Int = if (bytesServed < totalBytes) {
            bytesServed++
            0
        } else {
            -1
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (bytesServed >= totalBytes) return -1
            val count = minOf(length.toLong(), totalBytes - bytesServed).toInt()
            buffer.fill(0, offset, offset + count)
            bytesServed += count
            return count
        }
    }

    /** Sends one byte per read, forever, so only a deadline can end the read. */
    private class TrickleStream(private val gapMs: Long) : InputStream() {
        override fun read(): Int {
            Thread.sleep(gapMs)
            return ' '.code
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            buffer[offset] = read().toByte()
            return 1
        }
    }

    @Before
    fun startServer() {
        server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    }

    @After
    fun stopServer() {
        server.close()
    }

    private fun respondWith(status: Int, body: ByteArray, beforeResponding: () -> Unit = {}) {
        thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    val requestReader = socket.getInputStream().bufferedReader()
                    while (requestReader.readLine()?.isNotEmpty() == true) {
                        // Discard the request line and headers.
                    }
                    beforeResponding()
                    val header = "HTTP/1.1 $status Test\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().apply {
                        write(header.toByteArray())
                        write(body)
                        flush()
                    }
                }
            } catch (_: IOException) {
                // The client closes the connection once it has read its limit.
            }
        }
    }

    private fun request(path: String, timeout: Long? = null, method: RequestMethod = RequestMethod.GET) = APIRequest(
        endPoint = "http://127.0.0.1:${server.localPort}$path",
        method = method,
        headers = emptyMap(),
        timeout = timeout
    )

    @Test
    fun readBoundedReturnsWholeBodyBelowLimit() {
        val (text, exceeded) = Network.readBounded(ByteArrayInputStream("hello".toByteArray()), 10, DEADLINE_MS)

        assertEquals("hello", text)
        assertFalse(exceeded)
    }

    @Test
    fun readBoundedAcceptsBodyExactlyAtLimit() {
        val (text, exceeded) = Network.readBounded(ByteArrayInputStream(ByteArray(10) { 'a'.code.toByte() }), 10, DEADLINE_MS)

        assertEquals(10, text.length)
        assertFalse(exceeded)
    }

    @Test
    fun readBoundedStopsReadingOnceLimitIsExceeded() {
        val stream = CountingZeroStream(totalBytes = 8L * 1024 * 1024 * 1024)

        val (text, exceeded) = Network.readBounded(stream, Network.MAX_RESPONSE_BYTES, DEADLINE_MS)

        assertTrue(exceeded)
        assertEquals(Network.MAX_RESPONSE_BYTES, text.length)
        assertTrue(stream.bytesServed <= Network.MAX_RESPONSE_BYTES + 1)
    }

    @Test
    fun readBoundedLimitsDecodedSizeOfHighlyCompressedBody() {
        val compressed = ByteArrayOutputStream().also { sink ->
            GZIPOutputStream(sink).use { gzip ->
                val chunk = ByteArray(64 * 1024)
                repeat(512) { gzip.write(chunk) }
            }
        }.toByteArray()
        assertTrue("fixture must be small on the wire", compressed.size < 256 * 1024)

        val (text, exceeded) = Network.readBounded(GZIPInputStream(ByteArrayInputStream(compressed)), Network.MAX_RESPONSE_BYTES, DEADLINE_MS)

        assertTrue(exceeded)
        assertEquals(Network.MAX_RESPONSE_BYTES, text.length)
    }

    @Test
    fun readBoundedGivesUpOnTricklingBodyAtTheDeadline() {
        val startNanos = System.nanoTime()

        assertThrows(SocketTimeoutException::class.java) {
            Network.readBounded(TrickleStream(gapMs = 10), Network.MAX_RESPONSE_BYTES, 200)
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000
        assertTrue("took ${elapsedMs}ms", elapsedMs < 2_000)
    }

    @Test
    fun oversizedSettingsResponseIsRejected() = runBlocking {
        respondWith(200, ByteArray(Network.MAX_RESPONSE_BYTES + 1024) { 'a'.code.toByte() })

        val result = network.performAPIRequestWithResponse(request("/settings"))

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is ResponseTooLargeException)
    }

    @Test
    fun settingsResponseAtTheLimitIsAccepted() = runBlocking {
        respondWith(200, ByteArray(Network.MAX_RESPONSE_BYTES) { 'a'.code.toByte() })

        val result = network.performAPIRequestWithResponse(request("/settings"))

        assertEquals(Network.MAX_RESPONSE_BYTES, result.getOrNull()?.length)
    }

    @Test
    fun normalSettingsResponseIsReturnedUnchanged() = runBlocking {
        val body = """{"recording": {"is_enabled": true}, "sdk_config": {"config": {"record_sessions_percent": 25.5}}}"""
        respondWith(200, body.toByteArray())

        val result = network.performAPIRequestWithResponse(request("/settings"))

        assertEquals(body, result.getOrNull())
    }

    @Test
    fun oversizedErrorBodyIsTruncatedInTheFailureMessage() = runBlocking {
        respondWith(500, ByteArray(Network.MAX_RESPONSE_BYTES * 2) { 'e'.code.toByte() })

        val result = network.performAPIRequest(request("/record", method = RequestMethod.POST))

        val message = result.exceptionOrNull()?.message
        assertNotNull(message)
        assertTrue(message!!.startsWith("Error: 500 - "))
        assertTrue(message.length < Network.MAX_ERROR_BODY_BYTES + 100)
    }

    @Test
    fun errorResponseWithoutBodyIsAFailure() = runBlocking {
        respondWith(503, ByteArray(0))

        val result = network.performAPIRequest(request("/record", method = RequestMethod.POST))

        assertTrue(result.isFailure)
    }

    @Test
    fun slowServerHitsTheReadTimeout() = runBlocking {
        respondWith(200, "{}".toByteArray()) { Thread.sleep(2_000) }

        val result = network.performAPIRequestWithResponse(request("/settings", timeout = 300))

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SocketTimeoutException)
    }
}
