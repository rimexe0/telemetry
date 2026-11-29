package cyou.rime.telemetry.collector

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.time.Instant
import org.json.JSONObject

/**
 * Removes notifications from apps that are blocked right now: Android hides a
 * suspended app's notifications, but on 2026-10-06 an X notification still
 * showed on waking while X was suspended. Only explicitly blocked apps are
 * touched (the same set as root suspension), never calls, messages or system
 * apps. Separately, notifications are recorded only when the owner turned
 * that on. The same access follows what is playing ([NowPlayingWatch]).
 */
class TelemetryNotificationListenerService : NotificationListenerService() {
    /** What is playing, through this listener's access to media sessions. */
    private var nowPlaying: NowPlayingWatch? = null

    override fun onListenerConnected() {
        connected = this
        quietBlocked()
        nowPlaying?.stop()
        nowPlaying = NowPlayingWatch(this, android.content.ComponentName(this, TelemetryNotificationListenerService::class.java)).also { it.start() }
    }

    override fun onListenerDisconnected() {
        if (connected === this) connected = null
        nowPlaying?.stop()
        nowPlaying = null
    }

    override fun onDestroy() {
        nowPlaying?.stop()
        nowPlaying = null
        super.onDestroy()
    }

    override fun onNotificationPosted(statusBarNotification: StatusBarNotification) {
        quiet(statusBarNotification, blocked())
        holdBack(statusBarNotification)
        if (!PolicyStore(this).captureNotifications) return
        enqueue(statusBarNotification, "posted")
    }

    /** The blocked apps now, from the cached decision; empty when nothing is blocked. */
    private fun blocked(): Set<String> {
        val entry = NowCache.read(this) ?: return emptySet()
        val decision = BlockPolicy.current(this, entry.json)
        return AppSuspender.wanted(decision, { true }, PolicyEvents.systemSafe(this), packageName)
    }

    private fun quiet(notification: StatusBarNotification, blocked: Set<String>) {
        if (notification.packageName !in blocked) return
        runCatching { cancelNotification(notification.key) }
        // Which app tried, never what it said.
        PolicyEvents.record(this, "android.policy_notification_removed", "notification-removed:${notification.key}:${notification.postTime}", null,
            mapOf("package" to notification.packageName))
    }

    /** Removes what blocked apps are already showing, as a block starts. */
    fun quietBlocked() {
        val blocked = blocked()
        if (blocked.isEmpty()) return
        runCatching { activeNotifications }.getOrNull()?.forEach { quiet(it, blocked) }
    }

    /**
     * While the focus mode is on, other apps' notifications are snoozed until
     * it ends, so they come back afterwards; calls, alarms and essentials stay.
     */
    private fun holdBack(notification: StatusBarNotification, essentials: Set<String>? = null) {
        val until = FocusMode.until(this) ?: return
        val shown = essentials ?: EarnRuntime.now(this).essentials
        if (!FocusMode.holds(this, notification, shown)) return
        val millis = until.toEpochMilli() - System.currentTimeMillis()
        if (millis < 5_000L) return
        runCatching { snoozeNotification(notification.key, millis) }
    }

    /** Holds back what other apps are already showing, as focus starts. */
    fun holdBack() {
        if (!FocusMode.on(this)) return
        val essentials = EarnRuntime.now(this).essentials
        runCatching { activeNotifications }.getOrNull()?.forEach { holdBack(it, essentials) }
    }

    companion object {
        @Volatile var connected: TelemetryNotificationListenerService? = null
    }

    override fun onNotificationRemoved(statusBarNotification: StatusBarNotification) {
        if (!PolicyStore(this).captureNotifications) return
        enqueue(statusBarNotification, "removed")
    }

    private fun enqueue(statusBarNotification: StatusBarNotification, state: String) {
        val deviceId = DeviceIdentity.get(this)
        val notification = statusBarNotification.notification
        val payload = JSONObject()
            .put("state", state)
            .put("package_name", statusBarNotification.packageName)
            .put("notification_key", statusBarNotification.key)
            .put("notification_id", statusBarNotification.id)
            .put("post_time", Instant.ofEpochMilli(statusBarNotification.postTime).toString())
            .putNullable("title", notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString())
            .putNullable("text", notification.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        val sourceKey = "notification:${statusBarNotification.key}:$state"
        HealthQueue(this).enqueue(
            listOf(
                LocalObservation(
                    sourceInstanceKey = "android:$deviceId:notifications",
                    sourceKind = "android_notifications",
                    deviceId = deviceId,
                    sourceRecordKey = sourceKey,
                    kind = "android.notification.$state",
                    recordType = "notification",
                    occurredAt = Instant.ofEpochMilli(statusBarNotification.postTime).toString(),
                    endedAt = null,
                    collectedAt = Instant.now().toString(),
                    sourceSchemaVersion = "android-notification-listener-api-35",
                    payloadJson = payload.toString(),
                ),
            ),
        )
    }

    private fun JSONObject.putNullable(key: String, value: Any?): JSONObject = put(
        key,
        value ?: JSONObject.NULL,
    )
}
