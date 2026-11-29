package cyou.rime.telemetry.collector

import android.app.AutomaticZenRule
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.Condition
import android.service.notification.StatusBarNotification
import android.service.notification.ZenPolicy
import java.time.Duration
import java.time.Instant

/** What the phone does about the earn state right now. */
data class EarnNow(
    val state: EarnState?,
    val decision: BlockDecision?,
    /** A break: the break screen covers everything. */
    val rest: Boolean,
    val restUntil: Instant?,
    /** The phone's focus mode is on and other apps' notifications are held back. */
    val focus: Boolean,
    val focusUntil: Instant?,
    /** The essentials a break leaves open: the owner's, the dialer and messages. */
    val essentials: Set<String>,
)

/**
 * Follows the earn state on the phone: the break screen, the focus mode, the
 * running session's live notification and the widget. It is worked out from
 * the saved answer with the waiting actions on top ([EarnLocal]), so a
 * session started offline still rests on time. Applied on every change, every
 * collection cycle, and at the next moment something changes.
 */
object EarnRuntime {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var app: Context? = null
    private val next = Runnable { app?.let { apply(it) } }

    /** WhatsApp, as the owner named it an essential for breaks. */
    const val WHATSAPP = "com.whatsapp"

    fun now(context: Context, at: Instant = Instant.now()): EarnNow {
        val json = NowCache.read(context)?.json
        val actions = EarnActions.queue(context).entries()
        val state = EarnLocal.apply(Earn.parse(json), actions, at)?.takeIf { it.enabled }
        val decision = json?.let { BlockPolicy.current(context, it, at) }
        val urgentWaiting = actions.any { it.kind == EarnAction.URGENT }
        val session = state?.session
        val localRest = session?.resting == true
        val rest = state != null && (localRest || (decision?.rest == true && !urgentWaiting && session?.working != true && session?.open != true))
        val restUntil = when {
            !rest -> null
            localRest -> session?.breakEnd
            else -> json?.let { BlockPolicy.runUntil(it, at) { d -> d.rest } }
        }
        val focus = state != null && !rest && (session?.working == true || (decision?.focus == true && session?.open != true)) ||
            rest && (decision?.focus == true || state?.tasks?.firstOrNull { it.id == session?.taskId }?.done == false)
        val focusUntil = when {
            !focus -> null
            session?.working == true -> session.workEnd
            else -> json?.let { BlockPolicy.runUntil(it, at) { d -> d.focus } } ?: restUntil
        }
        // Only the owner's essentials, calls and messages: the home screen and settings are not a way out of a break.
        val essentials = decision?.alwaysAllowed.orEmpty() + messaging(context) + WHATSAPP
        return EarnNow(state, decision, rest, restUntil, focus, focusUntil, essentials)
    }

    /** The default SMS app and dialer, which a break leaves open. */
    private fun messaging(context: Context): Set<String> = setOfNotNull(
        runCatching { android.provider.Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull(),
        runCatching { context.getSystemService(android.telecom.TelecomManager::class.java).defaultDialerPackage }.getOrNull(),
        "com.android.server.telecom", "com.android.incallui",
    )

    /** Something earn changed on the phone: follow it at once, and send it. */
    fun changed(context: Context) {
        val appContext = context.applicationContext
        HabitWidgets.changed(appContext)
        main.post { apply(appContext) }
        Thread {
            runCatching {
                val flushed = EarnActions.flush(appContext)
                if (flushed.sent > 0) NowCache.refresh(appContext)
            }
            main.post { apply(appContext) }
        }.start()
    }

    /** Applies the state now and plans the next look. Main thread. */
    fun apply(context: Context) {
        val appContext = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { apply(appContext) }
            return
        }
        app = appContext
        val at = Instant.now()
        val state = runCatching { now(appContext, at) }.getOrNull() ?: return
        runCatching { BreakScreen.follow(appContext, state) }
        runCatching { FocusMode.set(appContext, state.focus, state.focusUntil) }
        runCatching { SessionNotice.update(appContext, state, at) }
        main.removeCallbacks(next)
        val json = NowCache.read(appContext)?.json
        val session = state.state?.session
        val soon = listOfNotNull(
            session?.phaseEnd, session?.workEnd?.minusSeconds((state.state.settings.windDownMinutes) * 60L), session?.breakEnd,
            json?.let { BlockPolicy.nextChange(it, at) },
        ).filter { it.isAfter(at) }.minOrNull()
        if (soon != null) main.postDelayed(next, Duration.between(at, soon).toMillis().coerceIn(500L, 15 * 60_000L) + 300L)
    }

    private var unlockWatch: Runnable? = null

    /** After the screen comes on, waits (up to two minutes) for the keyguard to go, then counts it as an unlock. */
    fun watchUnlock(context: Context) {
        val appContext = context.applicationContext
        unlockWatch?.let(main::removeCallbacks)
        val keyguard = appContext.getSystemService(android.app.KeyguardManager::class.java)
        val until = android.os.SystemClock.uptimeMillis() + 120_000L
        val check = object : Runnable {
            override fun run() {
                if (!keyguard.isKeyguardLocked) {
                    unlockWatch = null
                    runCatching { unlocked(appContext) }.onFailure { android.util.Log.w("EarnRuntime", "plan on unlock failed", it) }
                } else if (android.os.SystemClock.uptimeMillis() < until) main.postDelayed(this, 500L)
            }
        }
        unlockWatch = check
        main.postDelayed(check, 300L)
    }

    /** The first unlock of a day whose plan is not confirmed opens the plan screen, once. Never blocking. */
    fun unlocked(context: Context) {
        val now = now(context)
        val state = now.state ?: return
        if (state.confirmed || now.rest || state.day.isBlank()) return
        if (now.decision?.mode == "bedtime") return
        val preferences = context.getSharedPreferences("telemetry-earn-plan", Context.MODE_PRIVATE)
        if (preferences.getString("shown", null) == state.day) return
        preferences.edit().putString("shown", state.day).apply()
        android.util.Log.i("EarnRuntime", "first unlock of ${state.day}: opening the plan")
        // Started from the accessibility service when it runs: Android lets it open screens from the background.
        val starter: Context = TelemetryAccessibilityService.connected ?: context
        runCatching {
            starter.startActivity(Intent(starter, PlanActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(PlanActivity.EXTRA_MORNING, true))
        }.onFailure { android.util.Log.w("EarnRuntime", "plan screen could not open", it) }
    }
}

/**
 * The phone's own focus mode: an app-owned "Telemetry focus" mode (an
 * automatic zen rule, Android 10+, shown as a mode on Android 15+), with
 * Do Not Disturb's priority filter where rules can't be used. Other apps'
 * notifications are held back by the notification listener while it is on.
 */
object FocusMode {
    private const val PREFS = "telemetry-focus"
    private const val KEY_RULE = "rule"
    private const val KEY_FILTER_SET = "filter_set"
    private const val KEY_ON = "on"
    private const val KEY_UNTIL = "until"
    private val CONDITION: Uri = Uri.parse("condition://cyou.rime.telemetry.collector/focus")

    fun granted(context: Context): Boolean =
        runCatching { context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted }.getOrDefault(false)

    fun on(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, false)

    /** Until when notifications are held back. */
    fun until(context: Context): Instant? = prefs(context).getLong(KEY_UNTIL, 0L).takeIf { it > 0 }?.let(Instant::ofEpochMilli)

    fun set(context: Context, on: Boolean, until: Instant?) {
        val preferences = prefs(context)
        val was = preferences.getBoolean(KEY_ON, false)
        preferences.edit().putBoolean(KEY_ON, on).putLong(KEY_UNTIL, if (on) (until ?: Instant.now().plus(Duration.ofMinutes(25))).toEpochMilli() else 0L).apply()
        if (on == was && on) {
            TelemetryNotificationListenerService.connected?.holdBack()
            return
        }
        if (on == was) return
        if (on) TelemetryNotificationListenerService.connected?.holdBack()
        if (!granted(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val rule = rule(context, manager)
        if (rule != null) {
            runCatching {
                manager.setAutomaticZenRuleState(rule, Condition(CONDITION, "Telemetry focus", if (on) Condition.STATE_TRUE else Condition.STATE_FALSE))
            }.onSuccess { return }
        }
        // Without a rule: Do Not Disturb's priority filter, undone only when this app set it.
        if (on) {
            if (manager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
                manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                preferences.edit().putBoolean(KEY_FILTER_SET, true).apply()
            }
        } else if (preferences.getBoolean(KEY_FILTER_SET, false)) {
            manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            preferences.edit().putBoolean(KEY_FILTER_SET, false).apply()
        }
    }

    /** The app's rule, made once. */
    private fun rule(context: Context, manager: NotificationManager): String? {
        val preferences = prefs(context)
        preferences.getString(KEY_RULE, null)?.let { id -> if (runCatching { manager.getAutomaticZenRule(id) }.getOrNull() != null) return id }
        val policy = ZenPolicy.Builder()
            .allowCalls(ZenPolicy.PEOPLE_TYPE_ANYONE)
            .allowRepeatCallers(true)
            .allowMessages(ZenPolicy.PEOPLE_TYPE_CONTACTS)
            .allowAlarms(true)
            .allowMedia(true)
            .build()
        val configuration = ComponentName(context, MainActivity::class.java)
        val rule = if (Build.VERSION.SDK_INT >= 35) {
            AutomaticZenRule.Builder("Telemetry focus", CONDITION)
                .setType(AutomaticZenRule.TYPE_OTHER)
                .setConfigurationActivity(configuration)
                .setZenPolicy(policy)
                .setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                .setTriggerDescription("During a pomodoro")
                .setManualInvocationAllowed(false)
                .setEnabled(true)
                .build()
        } else {
            AutomaticZenRule("Telemetry focus", null, configuration, CONDITION, policy, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true)
        }
        val id = runCatching { manager.addAutomaticZenRule(rule) }.getOrNull() ?: return null
        preferences.edit().putString(KEY_RULE, id).apply()
        return id
    }

    /** Whether a posted notification is held back now: another app's, not a call, alarm or essential. */
    fun holds(context: Context, notification: StatusBarNotification, essentials: Set<String>): Boolean {
        if (!on(context)) return false
        val pkg = notification.packageName
        if (pkg == context.packageName || pkg in essentials || pkg == "android") return false
        val n = notification.notification
        if (notification.isOngoing || (n.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return false
        if (n.category in setOf(Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM, Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_TRANSPORT)) return false
        return true
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/**
 * The running session's ongoing notification: a countdown to the end of the
 * pomodoro, the break or the open time, promoted as a Live Update where
 * Android has them. Switchable in Notifications Telemetry sends.
 */
object SessionNotice {
    private const val CHANNEL = "telemetry-session"
    const val ID = 4301

    fun update(context: Context, now: EarnNow, at: Instant) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val state = now.state
        val session = state?.session
        if (session == null || !Notices.on(context, NoticeKind.SESSION)) {
            manager.cancel(ID)
            return
        }
        val task = EarnText.taskTitle(state, session.taskId)
        val (title, text, end, start) = when {
            session.resting -> Quad("Break", "Rest. Everything else waits.", session.breakEnd, session.workEnd)
            session.windDown -> Quad(task.ifBlank { "Pomodoro" }, "Winding down", session.workEnd, session.startedAt)
            session.working -> Quad(task.ifBlank { "Pomodoro" }, if (session.half) "Half a pomodoro" else "Pomodoro", session.workEnd, session.startedAt)
            else -> Quad(if (session.kind == "free") "Free time" else "Distractions open", if (session.grayscale) "In grayscale" else "Until the break", session.workEnd, session.startedAt)
        }
        if (end == null || !end.isAfter(at)) {
            manager.cancel(ID)
            return
        }
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Running pomodoro", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
            description = "The pomodoro or break that is running, with the time left."
        })
        val open = PendingIntent.getActivity(context, 31, Intent(context, MainActivity::class.java).setAction(MainActivity.OPEN_SESSION)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_session)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(true)
            .setWhen(end.toEpochMilli())
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setCategory(if (session.resting) Notification.CATEGORY_REMINDER else Notification.CATEGORY_PROGRESS)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        if (Build.VERSION.SDK_INT >= 36 && start != null) {
            // Android 16's Live Update: a progress-centred notification promoted to the status bar chip.
            val total = Duration.between(start, end).seconds.coerceAtLeast(1)
            val done = Duration.between(start, at).seconds.coerceIn(0, total)
            builder.setStyle(Notification.ProgressStyle()
                .setProgress((done * 1000 / total).toInt())
                .setStyledByProgress(true)
                .setProgressSegments(listOf(Notification.ProgressStyle.Segment(1000).setColor(if (session.resting) 0xFF8FA7C6.toInt() else 0xFFE0A458.toInt()))))
            builder.setShortCriticalText(EarnText.clock(end, at).substringBefore(':') + "m")
            builder.extras.putBoolean("android.requestPromotedOngoing", true)
        }
        runCatching { manager.notify(ID, builder.build()) }
    }

    private data class Quad(val a: String, val b: String, val c: Instant?, val d: Instant?)
}

/**
 * The app as a bubble (Android 11+): a "Telemetry" conversation whose
 * notification carries bubble metadata; the bubble shows the compact Today
 * and the running session ([BubbleActivity]).
 */
object Bubble {
    private const val CHANNEL = "telemetry-bubble"
    private const val SHORTCUT = "telemetry"
    const val ID = 4302

    fun available(): Boolean = Build.VERSION.SDK_INT >= 30

    fun show(context: Context) {
        if (!available()) return
        val person = android.app.Person.Builder().setName("Telemetry").setKey(SHORTCUT).setImportant(true)
            .setIcon(android.graphics.drawable.Icon.createWithResource(context, R.mipmap.ic_launcher)).build()
        val shortcutManager = context.getSystemService(android.content.pm.ShortcutManager::class.java)
        val shortcut = android.content.pm.ShortcutInfo.Builder(context, SHORTCUT)
            .setShortLabel("Telemetry")
            .setLongLived(true)
            .setPerson(person)
            .setIcon(android.graphics.drawable.Icon.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW))
            .setCategories(setOf("cyou.rime.telemetry.collector.category.BUBBLE"))
            .build()
        runCatching { shortcutManager.pushDynamicShortcut(shortcut) }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Telemetry bubble", NotificationManager.IMPORTANCE_HIGH).apply {
            setAllowBubbles(true)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            description = "Telemetry as a bubble over other apps, when you open it."
        })
        val target = Intent(context, BubbleActivity::class.java).setAction(Intent.ACTION_VIEW)
        val bubbleIntent = PendingIntent.getActivity(context, 32, target, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val metadata = Notification.BubbleMetadata.Builder(bubbleIntent, android.graphics.drawable.Icon.createWithResource(context, R.mipmap.ic_launcher))
            .setDesiredHeight(560)
            .setAutoExpandBubble(true)
            .setSuppressNotification(true)
            .build()
        val style = Notification.MessagingStyle(person).setConversationTitle("Telemetry")
            .addMessage("Today", System.currentTimeMillis(), person)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_session)
            .setContentTitle("Telemetry")
            .setContentText("Today")
            .setShortcutId(SHORTCUT)
            .setLocusId(android.content.LocusId(SHORTCUT))
            .addPerson(person)
            .setStyle(style)
            .setBubbleMetadata(metadata)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(bubbleIntent)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { manager.notify(ID, notification) }
        // Android shows no bubble until bubbles are allowed for the app: open that setting once asked.
        if (Build.VERSION.SDK_INT >= 31 && manager.bubblePreference == NotificationManager.BUBBLE_PREFERENCE_NONE) {
            runCatching {
                context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    fun hide(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)
}
