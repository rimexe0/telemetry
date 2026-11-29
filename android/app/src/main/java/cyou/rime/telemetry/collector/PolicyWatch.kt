package cyou.rime.telemetry.collector

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.Instant

/**
 * Runs once per collection cycle: refreshes the cached policy and notices when
 * blocking is switched off while the policy is blocking something. One bypass
 * is recorded and asked about once per episode.
 */
object PolicyWatch {
    private const val PREFS = "telemetry-policy-watch"
    private const val KEY_BYPASS_SINCE = "bypass_since"
    private const val CHANNEL = "telemetry-checkins"
    private const val NOTIFICATION_ID = 4201

    /** One talk with the server at a time; a check that finds one running applies the cached answer. */
    private val talking = java.util.concurrent.atomic.AtomicBoolean(false)
    /** An answer fetched or confirmed this recently is not fetched again, unless [check] is forced. */
    private val RECENT: java.time.Duration = java.time.Duration.ofSeconds(20)

    /**
     * With fetch false, applies the cached answer as it is, such as one that
     * just arrived. With [force], fetches even an answer that is recent.
     */
    fun check(context: Context, fetch: Boolean = true, force: Boolean = false) {
        val talk = fetch && talking.compareAndSet(false, true)
        try {
            if (talk) talk(context, force)
            apply(context)
        } finally {
            if (talk) talking.set(false)
        }
    }

    private fun talk(context: Context, force: Boolean) {
        // Habit edits and ticks made while the server was down go out first, oldest first.
        runCatching { HabitEdits.flush(context) }
        runCatching { HabitTicks.flush(context) }
        runCatching { EarnActions.flush(context) }
        runCatching { Door.flush(context) }
        if (force || !NowCache.fresh(context, RECENT)) NowCache.refresh(context)
    }

    private fun apply(context: Context) {
        val entry = NowCache.read(context)
        IncidentWatch.check(context, entry?.json)
        runCatching { PlaceReminders.evaluate(context, notify = false) }
        runCatching { HabitRuleWatch.check(context) }
        runCatching { FollowUpWatch.check(context, entry?.json) }
        runCatching { TurnWatch.check(context, entry?.json) }
        val decision = entry?.let { BlockPolicy.current(context, it.json) }
        // Optional root suspension; lifts everything when nothing should be blocked.
        runCatching { AppSuspender.reconcile(context, decision) }
        // Optional root watcher: puts back what was switched off, and reports it.
        runCatching { GuardRoot.sync(context, decision) }
        runCatching { GuardRoot.collectAttempts(context) }
        runCatching { Grayscale.reconcile(context, decision) }
        runCatching { TelemetryNotificationListenerService.connected?.quietBlocked() }
        // The break screen, focus mode and the running session's notification.
        runCatching { EarnRuntime.apply(context) }
        // The widget follows each cycle: a new day or an old copy shows even while offline.
        HabitWidgets.changed(context)
        val bypassed = decision?.active == true && !PolicyEvents.blockingEnabled(context)
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val openSince = preferences.getString(KEY_BYPASS_SINCE, null)
        when {
            bypassed && openSince == null -> {
                val since = Instant.now().toString()
                PolicyEvents.record(context, "android.policy_bypass", "bypass:$since", decision, mapOf("cause" to "blocking_turned_off"))
                preferences.edit().putString(KEY_BYPASS_SINCE, since).apply()
                notify(context, decision!!)
            }
            !bypassed && openSince != null -> {
                PolicyEvents.record(context, "android.policy_bypass_end", "bypass-end:$openSince", decision, mapOf("started_at" to openSince))
                preferences.edit().remove(KEY_BYPASS_SINCE).apply()
                context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
            }
        }
    }

    // Asked once per episode, and only while the owner wants these.
    private fun notify(context: Context, decision: BlockDecision) {
        if (!Notices.on(context, NoticeKind.BLOCKING_OFF)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Check-ins", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(NOTIFICATION_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Blocking is switched off")
            .setContentText("${decision.reason} What's going on?")
            .setStyle(Notification.BigTextStyle().bigText("${decision.reason} Blocking was switched off. What's going on?"))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }
}
