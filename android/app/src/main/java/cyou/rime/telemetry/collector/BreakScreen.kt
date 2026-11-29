package cyou.rime.telemetry.collector

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import cyou.rime.telemetry.collector.ui.BreakAction
import cyou.rime.telemetry.collector.ui.BreakOverlay
import java.time.Duration
import java.time.Instant

/**
 * The break screen (docs/tasks-and-pomodoro.md): while a break runs it covers
 * everything, over the accessibility service when it runs and as an app
 * overlay otherwise. It is drawn with Compose ([BreakOverlay]): the screen
 * fades to black, then colour drops land one after another across the break,
 * one for each stretch of the pomodoro ([BreakPainting]), with no numbers to
 * stare at; when the break ends it fades away. Call, Messages and WhatsApp
 * open those apps, and it steps aside while one of the essentials is in
 * front. "Urgent" ends the break;
 * distractions stay closed. Nothing else appears in a break.
 */
object BreakScreen {
    private val main = Handler(Looper.getMainLooper())
    private var root: ComposeView? = null
    private var owner: OverlayOwner? = null
    private var params: WindowManager.LayoutParams? = null
    private var host: Any? = null
    private var stepAside = false
    private var last: EarnNow? = null

    /** The break the scene shows: its start and end. */
    internal val span = mutableStateOf<Pair<Instant?, Instant?>>(null to null)
    /** The break's painting: its drops and their seed. */
    internal val painting = mutableStateOf(BreakPainting(19, BreakPainting.CALM))
    internal val confirming = mutableStateOf(false)
    /** The break has ended: the painting fades, then the window goes. */
    internal val leaving = mutableStateOf(false)
    /** How long the screen takes to go dark: slowly at a break's start, quickly when it comes back after a call. */
    internal val entrance = mutableIntStateOf(1800)
    /** Debug builds: draw the drops without the shader, as phones before Android 13 do. */
    internal var plain = false

    /** When this break was first seen, for a break whose start is not known. */
    private var seenUntil: Instant? = null
    private var seenAt: Instant? = null
    /** The break that has already come in once, so a return after a call comes in quickly. */
    private var shownUntil: Instant? = null
    /** Debug builds: a made-up break, from MainActivity's debug_break extra. */
    private var debugSpan: Pair<Instant, Instant>? = null
    private var debugPainting: BreakPainting? = null
    /** The break whose painting is shown, so it stays the same for the whole break. */
    private var paintedUntil: Instant? = null
    private var debugContext: Context? = null
    private val debugEnd = Runnable {
        debugSpan = null
        debugPainting = null
        debugContext?.let { EarnRuntime.apply(it) }
    }

    private val poll = object : Runnable {
        override fun run() {
            val context = (host as? Context) ?: return
            if (!stepAside) return
            val front = frontApp(context)
            val current = last
            if (front != null && current != null && front !in current.essentials && front != context.packageName) {
                stepAside = false
                follow(context, current)
            } else main.postDelayed(this, 3_000L)
        }
    }

    /** True while the break screen is on the screen (not while it fades out after the break). */
    val showing: Boolean get() = root != null && !leaving.value

    /** The app now in front, from the accessibility service. */
    fun foreground(context: Context, pkg: String) {
        val current = last ?: return
        if (!current.rest) return
        val essential = pkg in current.essentials && pkg != context.packageName
        if (essential != stepAside) {
            stepAside = essential
            follow(context, current)
        }
    }

    /** Shows, keeps or removes the screen for [state]. Main thread. */
    fun follow(context: Context, state: EarnNow) {
        val now = withDebug(state)
        last = now
        if (!now.rest) {
            stepAside = false
            confirming.value = false
            leave()
            return
        }
        if (stepAside) {
            remove()
            return
        }
        val service = TelemetryAccessibilityService.connected
        val wantedHost: Any? = service ?: context.applicationContext.takeIf { Settings.canDrawOverlays(it) }
        if (wantedHost == null) return
        span.value = spanOf(now)
        paint(now)
        if (root != null && host === wantedHost) {
            if (leaving.value) {
                leaving.value = false
                touchable(true)
            }
            return
        }
        remove()
        val hostContext = wantedHost as Context
        val until = span.value.second
        entrance.intValue = if (until != null && until == shownUntil) 900 else 1800
        shownUntil = until
        val lifecycle = OverlayOwner()
        val view = ComposeView(hostContext).apply {
            setViewTreeLifecycleOwner(lifecycle)
            setViewTreeSavedStateRegistryOwner(lifecycle)
            setViewTreeViewModelStoreOwner(lifecycle)
            setContent { BreakOverlay(actions(hostContext), onUrgent = { EarnActions.urgent(hostContext.applicationContext) }, onGone = { gone(this) }) }
        }
        val type = if (service != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        // Translucent, so the screen can fade to black over what was on it; it takes every touch all the same.
        val layout = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        lifecycle.start()
        runCatching { hostContext.getSystemService(WindowManager::class.java).addView(view, layout) }.onSuccess {
            root = view
            owner = lifecycle
            params = layout
            host = wantedHost
            leaving.value = false
        }.onFailure { lifecycle.destroy() }
    }

    /** The buttons a break offers: the essentials, WhatsApp only when it is installed. */
    private fun actions(context: Context): List<BreakAction> = listOfNotNull(
        BreakAction("Call") { open(context, Intent(Intent.ACTION_DIAL)) },
        BreakAction("SMS") { open(context, Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING)) },
        context.packageManager.getLaunchIntentForPackage(EarnRuntime.WHATSAPP)?.let { launch -> BreakAction("WhatsApp") { open(context, launch) } },
    )

    /** The break is over: the painting fades, then the window goes. Touches pass through at once. */
    private fun leave() {
        if (root == null) return
        if (leaving.value) return
        leaving.value = true
        touchable(false)
        // If no frame comes (the screen is off), the window still goes.
        val view = root
        main.postDelayed({ if (root === view && leaving.value) remove() }, 6_000L)
    }

    private fun gone(view: ComposeView) {
        if (root === view && leaving.value) remove()
    }

    private fun touchable(on: Boolean) {
        val view = root ?: return
        val layout = params ?: return
        val context = host as? Context ?: return
        layout.flags = if (on) layout.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else layout.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { context.getSystemService(WindowManager::class.java).updateViewLayout(view, layout) }
    }

    private fun remove() {
        val view = root ?: return
        val context = host as? Context
        runCatching { context?.getSystemService(WindowManager::class.java)?.removeView(view) }
        runCatching { view.disposeComposition() }
        owner?.destroy()
        root = null
        owner = null
        params = null
        host = null
        leaving.value = false
    }

    /** The break's start and end; a break with no known start starts when it was first seen. */
    private fun spanOf(now: EarnNow): Pair<Instant?, Instant?> {
        debugSpan?.let { return it }
        val until = now.restUntil
        val from = now.state?.session?.workEnd?.takeIf { until == null || it.isBefore(until) }
        if (from != null) return from to until
        if (seenUntil != until || seenAt == null) {
            seenUntil = until
            seenAt = Instant.now()
        }
        return seenAt to until
    }

    /**
     * The painting for this break. It is kept for the whole break, so it
     * does not change under the owner's eyes; only before the first drop
     * lands can the server's drops still replace it.
     */
    private fun paint(now: EarnNow) {
        val next = debugPainting ?: BreakPainting.of(now.state?.session)
        val (from, until) = span.value
        val landed = from != null && Duration.between(from, Instant.now()).toMillis() >= (BreakPainting.FIRST_SECONDS * 1000).toLong()
        if (paintedUntil != until || (!landed && painting.value != next)) {
            paintedUntil = until
            painting.value = next
        }
    }

    private fun withDebug(state: EarnNow): EarnNow {
        val span = debugSpan?.takeIf { Instant.now().isBefore(it.second) } ?: return state
        return state.copy(rest = true, restUntil = span.second)
    }

    /**
     * Debug builds only (MainActivity's debug_break): shows the break screen
     * for a made-up break of [seconds], already [from] of the way through
     * (0 to 1), painted with [drops] (made-up ones when null). Nothing is
     * recorded or sent.
     */
    fun debug(context: Context, seconds: Int, from: Float, plainDrops: Boolean, drops: List<String>?) {
        if (!BuildConfig.DEBUG) return
        val total = seconds.coerceIn(5, 3600) * 1000L
        val now = Instant.now()
        val start = now.minusMillis((total * from.coerceIn(0f, 0.99f)).toLong())
        val end = start.plusMillis(total)
        plain = plainDrops
        debugSpan = start to end
        debugPainting = BreakPainting(19, drops?.ifEmpty { null } ?: BreakPainting.SAMPLE)
        paintedUntil = null
        debugContext = context.applicationContext
        main.removeCallbacks(debugEnd)
        main.postDelayed(debugEnd, Duration.between(now, end).toMillis())
        EarnRuntime.apply(context)
    }

    /** Opens an essential; the screen steps aside while it is in front. */
    private fun open(context: Context, intent: Intent) {
        stepAside = true
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { stepAside = false }
        last?.let { follow(context, it) }
        // Without the accessibility service nothing says what is in front: look now and then.
        if (TelemetryAccessibilityService.connected == null) {
            host = context.applicationContext
            main.removeCallbacks(poll)
            main.postDelayed(poll, 5_000L)
        }
    }

    /** The app in front, from usage events of the last ten minutes. */
    private fun frontApp(context: Context): String? = runCatching {
        val manager = context.getSystemService(UsageStatsManager::class.java)
        val end = System.currentTimeMillis()
        val events = manager.queryEvents(end - 10 * 60_000L, end)
        val event = UsageEvents.Event()
        var latest: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) latest = event.packageName
        }
        latest
    }.getOrNull()
}

/** What Compose needs from a window that no activity owns: a lifecycle, saved state and view models. */
private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    fun start() {
        saved.performAttach()
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        if (registry.currentState == Lifecycle.State.INITIALIZED) return
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}
