package com.sakshammittal.tidybyte.feature.googlephotos.net

import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** One response. [contentLength] is -1 when the server sends none. */
class HttpResponse(val code: Int, val body: ByteArray, val contentLength: Long)

/**
 * The one place that opens a connection. Only the `google` build calls it, after the user signs in to Google Photos
 * (PRD §8). Failures to reach the server become `NoNetwork`. A 401 becomes `Unauthorized`, and any other error
 * status becomes `Http`.
 */
internal object HttpTransport {
    fun send(method: String, url: String, token: String?, body: String? = null): HttpResponse {
        val connection = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                if (token != null) setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            }
        } catch (e: IOException) {
            throw GooglePhotosError.NoNetwork
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            if (code == 401) throw GooglePhotosError.Unauthorized
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val bytes = if (method == "HEAD" || stream == null) ByteArray(0) else stream.use { it.readBytes() }
            if (code !in 200..299) throw GooglePhotosError.Http(code)
            return HttpResponse(code, bytes, connection.contentLengthLong)
        } catch (e: IOException) {
            throw GooglePhotosError.NoNetwork
        } finally {
            connection.disconnect()
        }
    }

    private const val TIMEOUT_MS = 30_000
}
