package cyou.rime.telemetry.collector

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Whether a newer release than this app is out, from GitHub's latest release
 * (owner 2026-11-30). Asked when the app opens and every few hours in the
 * background collection, with the last answer's ETag. Nothing about the owner
 * is sent; offline or failing, nothing is said.
 *
 * Opening an update first tells the server ([ReleaseCheckWorker]), so the
 * server installs the release before the phone calls its new addresses.
 */
object AppUpdate {
    private const val PREFS = "telemetry-update"
    private const val LATEST = "https://api.github.com/repos/rimexe0/telemetry/releases/latest"
    private const val RELEASES = "https://github.com/rimexe0/telemetry/releases"
    private val OBTAINIUM = listOf("dev.imranr.obtainium", "dev.imranr.obtainium.fdroid")

    /** While the app is open it asks at most this often. */
    val OPEN_EVERY: Duration = Duration.ofMinutes(10)
    /** The background collection asks at most this often. */
    val BACKGROUND_EVERY: Duration = Duration.ofHours(4)

    private val checking = AtomicBoolean(false)
    private var ready: MutableStateFlow<String?>? = null
    @Volatile private var toldServerAt = 0L

    /** The newer release's tag ("r98") while one is out, else null. */
    fun ready(context: Context): StateFlow<String?> = synchronized(this) {
        ready ?: MutableStateFlow(available(context)).also { ready = it }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun seen(context: Context): ReleaseSeen = prefs(context).let {
        ReleaseSeen(it.getString("tag", null), it.getString("url", null), it.getString("etag", null))
    }

    private fun available(context: Context): String? {
        prefs(context).getString("debug_tag", null)?.let { return it }
        return seen(context).tag?.takeIf { ReleaseTags.newer(it, BuildConfig.RELEASE_TAG) }
    }

    private fun changed(context: Context) {
        ready?.value = available(context)
    }

    /** Asks GitHub unless it was asked within [every]. Blocking IO; never throws. */
    fun check(context: Context, every: Duration) {
        if (!checking.compareAndSet(false, true)) return
        try {
            val prefs = prefs(context)
            val now = System.currentTimeMillis()
            val last = prefs.getLong("asked_at", 0L)
            if (last in (now - every.toMillis())..now) return
            // Counted before asking, so a failing network is not asked again each cycle.
            prefs.edit().putLong("asked_at", now).apply()
            val seen = seen(context)
            val after = ReleaseCheck.after(seen, runCatching { fetch(ReleaseCheck.ifNoneMatch(seen)) }.getOrNull())
            if (after != seen) prefs.edit().putString("tag", after.tag).putString("url", after.url).putString("etag", after.etag).apply()
            changed(context)
        } catch (_: Exception) {
        } finally {
            checking.set(false)
        }
    }

    private fun fetch(etag: String?): ReleaseAnswer {
        val connection = URL(LATEST).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.useCaches = false
            // The same headers each time: GitHub's ETag depends on them.
            connection.setRequestProperty("User-Agent", "telemetry-app")
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            etag?.let { connection.setRequestProperty("If-None-Match", it) }
            val status = connection.responseCode
            val body = if (status == 200) connection.inputStream.bufferedReader().use { it.readText() } else null
            return ReleaseAnswer(status, connection.getHeaderField("ETag"), body)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * The update row was tapped: the server is told in the background, and
     * Obtainium opens at once (the release page without it).
     */
    fun open(context: Context, tag: String) {
        tellServer(context.applicationContext)
        val launch = OBTAINIUM.firstNotNullOfOrNull { context.packageManager.getLaunchIntentForPackage(it) }
        val page = seen(context).url?.takeIf { seen(context).tag == tag } ?: "$RELEASES/tag/$tag"
        val intent = (launch ?: Intent(Intent.ACTION_VIEW, Uri.parse(page))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
        }
    }

    /** One POST per tap at most once a minute; one that can't be sent goes once the network is back. */
    private fun tellServer(context: Context) {
        val now = System.currentTimeMillis()
        if (now - toldServerAt < 60_000L) return
        toldServerAt = now
        Thread {
            if (!ReleaseCheckWorker.send(context)) runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    ReleaseCheckWorker.NAME,
                    ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<ReleaseCheckWorker>()
                        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                        .build(),
                )
            }
        }.apply { isDaemon = true }.start()
    }

    /** Debug builds (MainActivity's debug_update): shows [tag] as ready; blank shows what was really seen. */
    fun debugFake(context: Context, tag: String?) {
        val edit = prefs(context).edit()
        if (tag.isNullOrBlank()) edit.remove("debug_tag") else edit.putString("debug_tag", tag.trim())
        edit.apply()
        ready(context)
        changed(context)
    }
}

/**
 * Tells the server a release is being installed here (POST
 * /v1/device/release-check, answered 202), once: the network being back is
 * its only wait, and it is not tried again.
 */
class ReleaseCheckWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    companion object {
        const val NAME = "telemetry-release-check"

        /** True when the server took it. Blocking IO. */
        fun send(context: Context): Boolean =
            runCatching { DeviceApi.send(context, "POST", "/v1/device/release-check")?.status in 200..299 }.getOrDefault(false)
    }

    override suspend fun doWork(): Result {
        send(applicationContext)
        return Result.success()
    }
}
