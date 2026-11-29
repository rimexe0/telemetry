package cyou.rime.telemetry.collector

import android.annotation.SuppressLint
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Duration
import java.time.Instant
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The break screen (docs/tasks-and-pomodoro.md): while a break runs it covers
 * everything, over the accessibility service when it runs and as an app
 * overlay otherwise. A slow sky goes from dusk to dawn as the break passes,
 * with no numbers to stare at. Call, Messages and WhatsApp open those apps,
 * and it steps aside while one of the essentials is in front. "Urgent" ends
 * the break; distractions stay closed. Nothing else appears in a break.
 */
object BreakScreen {
    private val main = Handler(Looper.getMainLooper())
    private var root: FrameLayout? = null
    private var sky: SkyView? = null
    private var host: Any? = null
    private var stepAside = false
    private var foreground = ""
    private var last: EarnNow? = null
    private var confirming = false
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

    /** True while the break screen is on the screen. */
    val showing: Boolean get() = root != null

    /** The app now in front, from the accessibility service. */
    fun foreground(context: Context, pkg: String) {
        foreground = pkg
        val current = last ?: return
        if (!current.rest) return
        val essential = pkg in current.essentials && pkg != context.packageName
        if (essential != stepAside) {
            stepAside = essential
            follow(context, current)
        }
    }

    /** Shows, keeps or removes the screen for [now]. Main thread. */
    fun follow(context: Context, now: EarnNow) {
        last = now
        if (!now.rest) {
            stepAside = false
            confirming = false
            remove()
            return
        }
        if (stepAside) {
            remove()
            return
        }
        val service = TelemetryAccessibilityService.connected
        val wantedHost: Any? = service ?: context.applicationContext.takeIf { Settings.canDrawOverlays(it) }
        if (wantedHost == null) return
        if (root != null && host === wantedHost) {
            sky?.span(now.state?.session?.workEnd, now.restUntil)
            return
        }
        remove()
        val hostContext = wantedHost as Context
        val view = build(hostContext, now)
        val type = if (service != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE,
        ).apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        runCatching { hostContext.getSystemService(WindowManager::class.java).addView(view, params) }.onSuccess {
            root = view
            host = wantedHost
        }
    }

    private fun remove() {
        val view = root ?: return
        val context = host as? Context
        runCatching { context?.getSystemService(WindowManager::class.java)?.removeView(view) }
        sky?.stop()
        root = null
        sky = null
        host = null
    }

    @SuppressLint("SetTextI18n")
    private fun build(context: Context, now: EarnNow): FrameLayout {
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val frame = FrameLayout(context)
        // The sky and its round buttons stay their own; the label follows the look (Settings → Look).
        val panel = cyou.rime.telemetry.collector.ui.LookStore.read(context).style == cyou.rime.telemetry.collector.ui.LookStyle.PANEL
        val skyView = SkyView(context).also { it.span(now.state?.session?.workEnd, now.restUntil) }
        frame.addView(skyView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        sky = skyView

        val top = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(96), dp(24), 0)
        }
        top.addView(TextView(context).apply {
            text = "BREAK"
            textSize = 12f
            letterSpacing = 0.35f
            typeface = Typeface.create(if (panel) Typeface.MONOSPACE else Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.argb(200, 255, 255, 255))
            gravity = Gravity.CENTER
        })
        top.addView(TextView(context).apply {
            text = "Rest. Everything else waits."
            textSize = 19f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(Color.argb(235, 255, 255, 255))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        })
        frame.addView(top, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        val bottom = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), 0, dp(20), dp(40))
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun pill(label: String, onClick: () -> Unit) = TextView(context).apply {
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.argb(46, 255, 255, 255))
                setStroke(dp(1), Color.argb(90, 255, 255, 255))
            }
            setOnClickListener { onClick() }
        }.also { view ->
            row.addView(view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(5), 0, dp(5), 0) })
        }
        pill("Call") { open(context, Intent(Intent.ACTION_DIAL)) }
        pill("SMS") { open(context, Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING)) }
        context.packageManager.getLaunchIntentForPackage(EarnRuntime.WHATSAPP)?.let { launch -> pill("WhatsApp") { open(context, launch) } }
        bottom.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val urgentLine = TextView(context).apply {
            textSize = 13f
            setTextColor(Color.argb(150, 255, 255, 255))
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(22), dp(16), dp(6))
        }
        val confirm = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        fun small(label: String, onClick: () -> Unit) = TextView(context).apply {
            text = label
            textSize = 14f
            setTextColor(Color.argb(220, 255, 255, 255))
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { onClick() }
        }.also(confirm::addView)
        fun showUrgent() {
            urgentLine.text = if (confirming) "End the break for something urgent? Distractions stay closed." else "Urgent"
            confirm.visibility = if (confirming) View.VISIBLE else View.GONE
        }
        urgentLine.setOnClickListener {
            if (!confirming) {
                confirming = true
                showUrgent()
            }
        }
        small("Keep resting") {
            confirming = false
            showUrgent()
        }
        small("End the break") {
            confirming = false
            val app = context.applicationContext
            EarnActions.urgent(app)
        }
        showUrgent()
        bottom.addView(urgentLine)
        bottom.addView(confirm)
        frame.addView(bottom, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        return frame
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

/**
 * The break's sky: dusk at the start of the break, dawn at its end. The
 * colours, a slowly rising sun and fading stars carry the time; slow mist
 * drifts over dark hills. Nothing counts.
 */
class SkyView(context: Context) : View(context) {
    private var from: Instant? = null
    private var to: Instant? = null
    private var running = true
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mist = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stars = List(70) { index ->
        val random = java.util.Random(index * 7919L)
        floatArrayOf(random.nextFloat(), random.nextFloat() * 0.62f, 0.6f + random.nextFloat() * 1.6f, random.nextFloat() * 6.28f)
    }
    private val started = SystemClock.uptimeMillis()
    private var lastFrame = 0L

    fun span(start: Instant?, end: Instant?) {
        from = start
        to = end
        invalidate()
    }

    fun stop() {
        running = false
    }

    private fun progress(): Float {
        val start = from ?: return 0f
        val end = to ?: return 0f
        val total = Duration.between(start, end).toMillis().toFloat()
        if (total <= 0f) return 1f
        return (Duration.between(start, Instant.now()).toMillis() / total).coerceIn(0f, 1f)
    }

    private fun mix(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val p = progress()
        // Eased, so the change is felt more than seen.
        val t = (0.5f - 0.5f * cos(PI.toFloat() * p))
        val seconds = (SystemClock.uptimeMillis() - started) / 1000f

        val topColor = mix(Color.rgb(14, 16, 42), Color.rgb(118, 160, 205), t)
        val midColor = mix(Color.rgb(58, 38, 88), Color.rgb(236, 196, 180), t)
        val lowColor = mix(Color.rgb(196, 98, 76), Color.rgb(255, 222, 160), t)
        paint.shader = LinearGradient(0f, 0f, 0f, h * 0.78f, intArrayOf(topColor, midColor, lowColor), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        // Stars fade as the light comes, twinkling very slowly.
        for (star in stars) {
            val alpha = ((1f - t * 1.4f).coerceIn(0f, 1f) * (0.55f + 0.45f * sin(seconds * 0.35f + star[3]))).coerceIn(0f, 1f)
            if (alpha <= 0.02f) continue
            paint.color = Color.argb((alpha * 210).toInt(), 255, 250, 235)
            canvas.drawCircle(star[0] * w, star[1] * h, star[2] * resources.displayMetrics.density, paint)
        }

        // The sun rises from below the hills to a little above them.
        val horizon = h * 0.74f
        val radius = w * 0.13f
        val sunY = horizon + radius * 1.2f - (h * 0.30f) * t
        val breathe = 1f + 0.025f * sin(seconds * 0.5f)
        paint.shader = RadialGradient(w * 0.5f, sunY, radius * 3.2f * breathe,
            intArrayOf(Color.argb(150, 255, 214, 150), Color.argb(0, 255, 200, 140)), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(w * 0.5f, sunY, radius * 3.2f * breathe, paint)
        paint.shader = null
        paint.color = mix(Color.rgb(255, 170, 120), Color.rgb(255, 240, 205), t)
        canvas.drawCircle(w * 0.5f, sunY, radius, paint)

        // Mist drifting slowly across, soft-edged.
        for (band in 0 until 3) {
            val y = horizon - h * (0.06f + band * 0.07f)
            val shift = ((seconds * (6f + band * 3f)) % (w * 2)) - w
            val cx = shift + w * 0.55f
            mist.shader = RadialGradient(0f, 0f, 1f, intArrayOf(Color.argb(34 + band * 10, 255, 255, 255), Color.argb(0, 255, 255, 255)), null, Shader.TileMode.CLAMP)
            canvas.save()
            canvas.translate(cx, y)
            canvas.scale(w * 0.6f, h * 0.03f)
            canvas.drawCircle(0f, 0f, 1f, mist)
            canvas.restore()
        }

        // Two layers of hills.
        drawHills(canvas, w, h, horizon - h * 0.02f, h * 0.045f, 1.7f, seconds * 0.02f, mix(Color.rgb(40, 30, 62), Color.rgb(96, 110, 140), t))
        drawHills(canvas, w, h, horizon + h * 0.04f, h * 0.06f, 1.1f, 1.3f, mix(Color.rgb(16, 14, 30), Color.rgb(46, 58, 78), t))

        if (running && isAttachedToWindow) {
            // About 20 frames a second is plenty for something this slow.
            val nowMs = SystemClock.uptimeMillis()
            val wait = (50L - (nowMs - lastFrame)).coerceIn(0L, 50L)
            lastFrame = nowMs + wait
            postInvalidateDelayed(wait)
        }
    }

    private val hills = Path()

    private fun drawHills(canvas: Canvas, w: Float, h: Float, base: Float, amp: Float, freq: Float, phase: Float, color: Int) {
        hills.reset()
        hills.moveTo(0f, h)
        var x = 0f
        val step = w / 48f
        while (x <= w + step) {
            val y = base - amp * (0.6f * sin(x / w * PI.toFloat() * 2 * freq + phase) + 0.4f * sin(x / w * PI.toFloat() * 5.3f * freq + phase * 1.7f))
            hills.lineTo(x, y)
            x += step
        }
        hills.lineTo(w, h)
        hills.close()
        paint.color = color
        canvas.drawPath(hills, paint)
    }
}
