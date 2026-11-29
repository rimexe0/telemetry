package cyou.rime.telemetry.collector

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

/**
 * Calls a paired device makes to the Telemetry server.
 *
 * After calls fail to reach the server, the ones in the next few seconds
 * (doubling to a minute) give up at once instead of each waiting out its own
 * timeouts, so a slow or missing server holds nothing up; any answer, or the
 * network coming back, ends the pause.
 */
object DeviceApi {
    @Volatile private var failures = 0
    @Volatile private var pausedUntil = 0L

    internal fun pauseAfter(failures: Int): Long = minOf(2_000L shl failures.coerceIn(1, 5), 60_000L)

    private fun paused(): Boolean = System.currentTimeMillis() < pausedUntil

    private fun failed() {
        failures = (failures + 1).coerceAtMost(5)
        pausedUntil = System.currentTimeMillis() + pauseAfter(failures)
    }

    private fun reached() {
        failures = 0
        pausedUntil = 0L
    }

    /** The network is back: ends a pause after failures. True when there was one. */
    fun networkBack(): Boolean {
        val was = failures > 0
        reached()
        return was
    }

    /** Returns the response body, or null when offline, unpaired or refused. Blocking IO. */
    fun get(context: Context, path: String): String? = call(context, "GET", path, null)

    /** A call that changes something, with an optional JSON body; true when the server accepted it. Blocking IO. */
    fun post(context: Context, path: String, body: String? = null): Boolean = call(context, "POST", path, body) != null

    /** What the server answered: its status and body, refusals included. */
    data class Answer(val status: Int, val body: String)

    /**
     * Like [post], but keeps a refusal's status and body, so a 409's message
     * can be shown as the server gave it. Null when the server could not be
     * reached or the phone is not paired. Blocking IO.
     */
    fun send(context: Context, method: String, path: String, body: String? = null): Answer? {
        val config = DeliveryConfig(context)
        val token = config.token() ?: return null
        if (paused()) return null
        val headers = mutableMapOf(
            "Authorization" to "Bearer $token",
            "X-Telemetry-Device-ID" to DeviceIdentity.get(context),
            "Accept" to "application/json",
        )
        if (body != null) headers["Content-Type"] = "application/json"
        // Through the sealed relay first; the direct address (Tailscale) only
        // when the relay cannot be reached.
        SealedChannel.configured(context)?.let { channel ->
            val answer = try {
                channel.exchange(method, path, headers, body?.toByteArray(), 10_000, 10_000)
            } catch (_: java.io.IOException) {
                null
            }
            if (answer != null) {
                reached()
                return Answer(answer.status, String(answer.body, Charsets.UTF_8))
            }
        }
        return runCatching {
            val connection = URL(config.serverUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                if (body != null) {
                    connection.doOutput = true
                    connection.outputStream.use { it.write(body.toByteArray()) }
                }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                Answer(status, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
            } finally {
                connection.disconnect()
            }
        }.getOrNull().also { if (it != null) reached() else failed() }
    }

    /**
     * Waits up to 50 seconds for the answer to /v1/device/now to differ from
     * [fingerprint]. Returns the new body, an empty string when nothing
     * changed, or null when the server could not be reached. Blocking IO.
     */
    fun waitNow(context: Context, fingerprint: String): String? {
        val config = DeliveryConfig(context)
        val token = config.token() ?: return null
        if (paused()) return null
        val path = "/v1/device/now?places=1&timeout=50&wait=" + java.net.URLEncoder.encode(fingerprint, "UTF-8")
        val headers = mapOf("Authorization" to "Bearer $token", "X-Telemetry-Device-ID" to DeviceIdentity.get(context), "Accept" to "application/json")
        SealedChannel.configured(context)?.let { channel ->
            val answer = try {
                channel.exchange("GET", path, headers, null, 10_000, 75_000)
            } catch (_: java.io.IOException) {
                null
            }
            if (answer != null) {
                reached()
                return when (answer.status) {
                    200 -> String(answer.body, Charsets.UTF_8)
                    304 -> ""
                    else -> null
                }
            }
        }
        var answered = false
        return runCatching {
            val connection = URL(config.serverUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 75_000
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                val status = connection.responseCode
                answered = true
                when (status) {
                    200 -> connection.inputStream.bufferedReader().use { it.readText() }
                    304 -> ""
                    else -> null
                }
            } finally {
                connection.disconnect()
            }
        }.getOrNull().also { if (answered) reached() else failed() }
    }

    private fun call(context: Context, method: String, path: String, body: String?): String? =
        send(context, method, path, body)?.takeIf { it.status == 200 }?.body
}
