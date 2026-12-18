package com.mixpanel.android.sessionreplay.network

import com.mixpanel.android.sessionreplay.logging.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

enum class RequestMethod {
    GET,
    POST
}

data class APIRequest(
    val endPoint: String,
    val method: RequestMethod,
    val requestBody: ByteArray? = null,
    val queryItems: List<Pair<String, String>>? = null,
    val headers: Map<String, String>,
    val timeout: Long? = null
)

internal class ResponseTooLargeException(maxBytes: Int) : IOException("Response body is larger than $maxBytes bytes")

open class Network {
    internal companion object {
        const val MAX_RESPONSE_BYTES = 1024 * 1024
        const val MAX_ERROR_BODY_BYTES = 4 * 1024
        const val MAX_CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_READ_TIMEOUT_MS = 60_000

        /**
         * Reads at most [maxBytes] decoded bytes as UTF-8 text. Returns the text read and whether
         * the stream held more than [maxBytes], in which case the text is cut at [maxBytes].
         *
         * Throws [SocketTimeoutException] once the read has run longer than [deadlineMs]. The
         * deadline is checked between reads, so a single blocked read can overrun it by up to the
         * connection read timeout.
         */
        fun readBounded(stream: InputStream, maxBytes: Int, deadlineMs: Long): Pair<String, Boolean> {
            val deadlineNanos = System.nanoTime() + deadlineMs * 1_000_000
            val buffer = ByteArray(READ_CHUNK_BYTES)
            val collected = ByteArrayOutputStream()
            var exceeded = false
            while (true) {
                if (System.nanoTime() - deadlineNanos > 0) {
                    throw SocketTimeoutException("Response body was not fully received within $deadlineMs ms")
                }
                val remaining = maxBytes + 1 - collected.size()
                val bytesRead = stream.read(buffer, 0, minOf(buffer.size, remaining))
                if (bytesRead < 0) break
                collected.write(buffer, 0, bytesRead)
                if (collected.size() > maxBytes) {
                    exceeded = true
                    break
                }
            }
            val bytes = collected.toByteArray()
            return String(bytes, 0, minOf(bytes.size, maxBytes), Charsets.UTF_8) to exceeded
        }

        private const val READ_CHUNK_BYTES = 8 * 1024
    }

    open suspend fun performAPIRequest(apiRequest: APIRequest): Result<Unit> =
        executeAPIRequest(apiRequest) { _ -> Result.success(Unit) }

    open suspend fun performAPIRequestWithResponse(apiRequest: APIRequest): Result<String> =
        executeAPIRequest(apiRequest) { connection ->
            val (response, exceeded) = connection.inputStream.use {
                readBounded(it, MAX_RESPONSE_BYTES, connection.readTimeout.toLong())
            }
            if (exceeded) {
                Result.failure(ResponseTooLargeException(MAX_RESPONSE_BYTES))
            } else {
                Result.success(response)
            }
        }

    private suspend fun <T> executeAPIRequest(
        apiRequest: APIRequest,
        onSuccess: (HttpURLConnection) -> Result<T>
    ): Result<T> = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = buildURL(apiRequest)
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = apiRequest.method.name

            val readTimeoutMs = apiRequest.timeout?.toInt() ?: DEFAULT_READ_TIMEOUT_MS
            connection.connectTimeout = minOf(readTimeoutMs, MAX_CONNECT_TIMEOUT_MS)
            connection.readTimeout = readTimeoutMs

            apiRequest.headers.forEach { (key, value) ->
                connection.setRequestProperty(key, value)
            }

            apiRequest.requestBody?.let {
                connection.doOutput = true
                connection.outputStream.use { os ->
                    os.write(it)
                }
            }

            Logger.debug(message = "Fetching URL")
            Logger.debug(message = connection.url.toString())

            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                onSuccess(connection)
            } else {
                val errorMessage = connection.errorStream
                    ?.use { readBounded(it, MAX_ERROR_BODY_BYTES, readTimeoutMs.toLong()).first }
                    .orEmpty()
                Result.failure(Exception("Error: ${connection.responseCode} - $errorMessage"))
            }
        } catch (e: Throwable) {
            Logger.error(message = "Error in network request: ${e.message}")
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    private fun buildURL(apiRequest: APIRequest): URL {
        val urlBuilder = StringBuilder(apiRequest.endPoint)

        apiRequest.queryItems?.let {
            if (it.isNotEmpty()) {
                urlBuilder.append("?")
                it.forEachIndexed { index, (key, value) ->
                    urlBuilder
                        .append(URLEncoder.encode(key, "UTF-8"))
                        .append("=")
                        .append(URLEncoder.encode(value, "UTF-8"))
                    if (index < it.size - 1) {
                        urlBuilder.append("&")
                    }
                }
            }
        }
        return URL(urlBuilder.toString())
    }
}
