package cyou.rime.telemetry.collector.ui

import android.graphics.RuntimeShader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import cyou.rime.telemetry.collector.BreakScreen
import java.time.Instant
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** A button the break offers: Call, SMS or WhatsApp. */
class BreakAction(val label: String, val onClick: () -> Unit)

/**
 * The break screen's content, drawn in its own window over everything: the
 * sky, the words, the essentials and the small Urgent button. It comes in
 * slowly over what was on the screen and, when the break ends, turns to dawn
 * and fades away. It follows neither look: the sky has its own colours and
 * the buttons are made of its light.
 */
@Composable
fun BreakOverlay(actions: List<BreakAction>, onUrgent: () -> Unit, onGone: () -> Unit) {
    val span by BreakScreen.span
    val leaving by BreakScreen.leaving
    val entranceMs = remember { BreakScreen.entrance.intValue }
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, tween(entranceMs, easing = CubicBezierEasing(0.33f, 0f, 0.2f, 1f))) }
    val leave = remember { Animatable(0f) }
    LaunchedEffect(leaving) {
        if (leaving) {
            leave.animateTo(1f, tween(LEAVE_MS, easing = LinearEasing))
            onGone()
        } else if (leave.value > 0f) leave.animateTo(0f, tween(700))
    }
    MaterialTheme(colorScheme = darkColorScheme()) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = enter.value * (1f - smooth(0.55f, 1f, leave.value)) }) {
            BreakSky(span.first, span.second, Modifier.fillMaxSize(), leave = { leave.value }, plain = BreakScreen.plain, slowStart = entranceMs > 1500)
            // The words and buttons come after the sky and go before it.
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = smooth(0.3f, 1f, enter.value) * (1f - smooth(0f, 0.3f, leave.value)) }) {
                Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(top = 96.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("BREAK", color = Color.White.copy(alpha = 0.62f), fontSize = 12.sp, letterSpacing = 0.42.em, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(12.dp))
                    Text("Rest. Everything else waits.", color = Color.White.copy(alpha = 0.93f), fontSize = 21.sp, fontWeight = FontWeight.Light, textAlign = TextAlign.Center)
                }
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (action in actions) GlassButton(action.label, Modifier.weight(1f)) { action.onClick() }
                    }
                    Spacer(Modifier.height(10.dp))
                    Urgent(onUrgent)
                }
            }
        }
    }
}

/** "Urgent", and once tapped its question: the break ends only after a second yes. */
@Composable
private fun Urgent(onUrgent: () -> Unit) {
    val confirming by BreakScreen.confirming
    AnimatedContent(
        confirming,
        transitionSpec = { (fadeIn(tween(600, delayMillis = 120)) + slideInVertically(tween(600)) { it / 4 }) togetherWith fadeOut(tween(250)) },
        label = "urgent",
    ) { asking ->
        if (!asking) {
            Text(
                "Urgent",
                Modifier.clip(RoundedCornerShape(50)).clickable(role = Role.Button) { BreakScreen.confirming.value = true }.padding(horizontal = 22.dp, vertical = 14.dp),
                color = Color.White.copy(alpha = 0.5f), fontSize = 13.sp, letterSpacing = 0.14.em,
            )
        } else Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("End the break for something urgent? Distractions stay closed.", Modifier.padding(horizontal = 12.dp),
                color = Color.White.copy(alpha = 0.82f), fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 20.sp)
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassButton("Keep resting", Modifier.weight(1f), height = 46.dp) { BreakScreen.confirming.value = false }
                GlassButton("End the break", Modifier.weight(1f), height = 46.dp, warm = true) {
                    BreakScreen.confirming.value = false
                    onUrgent()
                }
            }
        }
    }
}

/** A button made of the sky's light: frosted, lit from above, springing back when pressed. */
@Composable
private fun GlassButton(text: String, modifier: Modifier = Modifier, height: Dp = 54.dp, warm: Boolean = false, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.93f else 1f, spring(dampingRatio = 0.42f, stiffness = 520f), label = "press")
    val glow by animateFloatAsState(if (pressed) 1f else 0f, spring(stiffness = 300f), label = "glow")
    val shape = RoundedCornerShape(percent = 50)
    val tint = if (warm) Color(0xFFFFB98A) else Color(0xFFBFD8FF)
    Box(
        modifier.height(height).graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(Brush.verticalGradient(listOf(lerp(Color.White, tint, 0.5f).copy(alpha = 0.17f + 0.1f * glow), tint.copy(alpha = 0.05f + 0.06f * glow))))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.07f))), shape)
            .clickable(interaction, ripple(color = tint), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color.White.copy(alpha = 0.95f), fontSize = 15.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.02.em, maxLines = 1)
    }
}

private const val LEAVE_MS = 3400

/** The time the scene has run, and the phone's tilt eased towards where it is held. */
private class SceneClock {
    var seconds by mutableFloatStateOf(0f)
    var tiltX = 0f
    var tiltY = 0f
    @Volatile var targetX = 0f
    @Volatile var targetY = 0f
}

@Composable
private fun rememberSceneClock(): SceneClock {
    val clock = remember { SceneClock() }
    LaunchedEffect(clock) {
        var first = -1L
        while (true) withFrameNanos { now ->
            if (first < 0) first = now
            clock.tiltX += (clock.targetX - clock.tiltX) * 0.035f
            clock.tiltY += (clock.targetY - clock.tiltY) * 0.035f
            clock.seconds = (now - first) / 1_000_000_000f
        }
    }
    // A little parallax from how the phone is held: gravity, a few times a second.
    val context = LocalContext.current
    DisposableEffect(context) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                clock.targetX = (event.values[0] / 9.81f).coerceIn(-1f, 1f)
                clock.targetY = (event.values[1] / 9.81f - 0.7f).coerceIn(-1f, 1f)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        if (sensor != null) sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensors?.unregisterListener(listener) }
    }
    return clock
}

/**
 * The break's sky. At the start it is dusk: the sun sinks behind the hills.
 * As the break passes the light goes, stars come out one by one, the aurora
 * and a faint nebula wake, and the moon rises; at the end of the break it
 * is high. [leave] (0 to 1) brings the dawn. Nothing counts.
 *
 * The sky, nebula and aurora are drawn at a quarter of the screen's
 * resolution (they are soft): on Android 13 and later as one AGSL shader,
 * before that, or with [plain], with gradients.
 */
@Composable
fun BreakSky(from: Instant?, to: Instant?, modifier: Modifier = Modifier, leave: () -> Float = { 0f }, plain: Boolean = false, slowStart: Boolean = true) {
    val clock = rememberSceneClock()
    val shader = remember(plain) { if (!plain && Build.VERSION.SDK_INT >= 33) runCatching { SkyShader() }.getOrNull() else null }
    val density = LocalDensity.current.density
    val emergeSeconds = if (slowStart) 8f else 2f
    fun night(): Float = ease(progress(from, to))
    BoxWithConstraints(modifier) {
        // The sky, nebula and aurora are soft: they are drawn at a quarter of the resolution and enlarged.
        val w = (constraints.maxWidth + SHADER_SCALE - 1) / SHADER_SCALE
        val h = (constraints.maxHeight + SHADER_SCALE - 1) / SHADER_SCALE
        val px = LocalDensity.current
        Canvas(
            Modifier.size(with(px) { w.toDp() }, with(px) { h.toDp() }).graphicsLayer {
                scaleX = SHADER_SCALE.toFloat()
                scaleY = SHADER_SCALE.toFloat()
                transformOrigin = TransformOrigin(0f, 0f)
                compositingStrategy = CompositingStrategy.Offscreen
            },
        ) {
            val t = clock.seconds
            val dawn = smooth(0f, 0.7f, leave())
            if (shader != null && Build.VERSION.SDK_INT >= 33) {
                shader.set(size, t, night(), smooth(0f, emergeSeconds, t), dawn, clock.tiltX, clock.tiltY, HORIZON)
                drawRect(shader.brush)
            } else drawPlainSky(Scene(t, night(), smooth(0f, emergeSeconds, t), dawn, clock.tiltX, clock.tiltY, density / SHADER_SCALE))
        }
        Canvas(Modifier.fillMaxSize()) {
            val t = clock.seconds
            drawScene(Scene(t, night(), smooth(0f, emergeSeconds, t), smooth(0f, 0.7f, leave()), clock.tiltX, clock.tiltY, density))
        }
    }
}

private const val SHADER_SCALE = 4
private const val HORIZON = 0.70f

private class Scene(val t: Float, val night: Float, val emerge: Float, val dawn: Float, val tiltX: Float, val tiltY: Float, val density: Float)

private fun progress(from: Instant?, to: Instant?): Float {
    val start = from ?: return 0f
    val end = to ?: return 0f
    val total = (end.toEpochMilli() - start.toEpochMilli()).toFloat()
    if (total <= 0f) return 1f
    return ((System.currentTimeMillis() - start.toEpochMilli()) / total).coerceIn(0f, 1f)
}

/** Eased so the change is felt more than seen. */
private fun ease(p: Float): Float = 0.5f - 0.5f * cos(PI.toFloat() * p)

private fun smooth(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun mix(a: Color, b: Color, t: Float): Color = lerp(a, b, t.coerceIn(0f, 1f))

// The sky's colours: dusk, night and dawn.
private val DuskTop = Color(0xFF1F1E52)
private val DuskMid = Color(0xFF73407F)
private val DuskLow = Color(0xFFF98F61)
private val NightTop = Color(0xFF03040D)
private val NightMid = Color(0xFF090D24)
private val NightLow = Color(0xFF172245)
private val DawnTop = Color(0xFF6B84C2)
private val DawnLow = Color(0xFFFFD2A0)
private val AuroraGreen = Color(0xFF45F2B4)
private val AuroraViolet = Color(0xFF9B6BFF)

/** The sky without the shader: gradients for the light, soft blobs for the nebula, curtains of paths for the aurora. */
private fun DrawScope.drawPlainSky(s: Scene) {
    val w = size.width
    val h = size.height
    val horizon = h * HORIZON
    val top = mix(DuskTop, NightTop, s.night)
    val mid = mix(DuskMid, NightMid, s.night)
    val low = mix(DuskLow, NightLow, s.night)
    drawRect(Brush.verticalGradient(0f to top, 0.6f to mid, 1f to low, startY = 0f, endY = horizon))
    // Nebula: three soft clouds drifting very slowly.
    val cloud = s.night * s.emerge * 0.5f
    if (cloud > 0.01f) {
        for (i in 0 until 3) {
            val c = Offset(w * (0.2f + 0.3f * i + 0.05f * sin(s.t * 0.01f + i * 2f)), h * (0.14f + 0.08f * ((i * 7) % 3)) + h * 0.02f * cos(s.t * 0.013f + i))
            val r = w * (0.55f + 0.1f * i)
            val color = if (i == 1) Color(0xFF2A3D7A) else Color(0xFF55287A)
            drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.55f * cloud), Color.Transparent), c, r), r, c)
        }
    }
    // Aurora: curtains of strands along slow waves, bright at their foot and fading upwards.
    val aurora = s.emerge * smooth(0.12f, 0.75f, s.night) * (1f - s.dawn) * 0.6f
    if (aurora > 0.01f) {
        val strips = 48
        val stripWidth = w / strips
        val soft = h * 0.025f
        for (k in 0 until 3) {
            val curtain = h * (0.13f + 0.04f * k)
            val foot = curtain / (curtain + soft)
            val brush = Brush.verticalGradient(
                0f to Color.Transparent, foot * 0.5f to AuroraViolet.copy(alpha = 0.3f), foot to AuroraGreen.copy(alpha = 0.9f), 1f to Color.Transparent,
                startY = 0f, endY = curtain + soft,
            )
            val strength = aurora * (0.9f - 0.2f * k)
            for (i in 0 until strips) {
                val x = stripWidth * i
                val u = x / w * (w / h)
                val y = h * (0.30f + 0.07f * k + 0.05f * sin(u * (1.1f + 0.3f * k) + s.t * (0.025f + 0.01f * k) + k * 2.1f) + 0.02f * sin(u * 5.3f + s.t * 0.04f + k))
                val rays = 0.4f + 0.6f * (0.5f + 0.5f * sin(x / w * 37f + s.t * 0.07f + k * 3f)) * (0.6f + 0.4f * sin(x / w * 91f - s.t * 0.05f + k))
                translate(0f, y - curtain) { drawRect(brush, Offset(x, 0f), Size(stripWidth + 1f, curtain + soft), alpha = (strength * rays).coerceIn(0f, 1f)) }
            }
        }
    }
    // The glow along the horizon: warm at dusk, cold at night.
    val glow = mix(Color(0xFFFF8A4C), Color(0xFF1C4A66), s.night)
    drawRect(Brush.verticalGradient(listOf(Color.Transparent, glow.copy(alpha = 0.45f), Color.Transparent), startY = horizon - h * 0.2f, endY = horizon + h * 0.08f))
    if (s.dawn > 0f) drawRect(Brush.verticalGradient(listOf(DawnTop, DawnLow), startY = 0f, endY = horizon), alpha = s.dawn)
}

private class Star(seed: Int) {
    private val random = java.util.Random(seed * 7919L + 3)
    val big = random.nextFloat() < 0.12f
    val x = random.nextFloat()
    val y = random.nextFloat().pow(1.25f) * 0.64f
    val radius = if (big) 1.1f + random.nextFloat() * 0.9f else 0.35f + random.nextFloat() * 0.7f
    /** How far into the night it comes out: the bright ones first. */
    val threshold = if (big) 0.04f + random.nextFloat() * 0.4f else 0.18f + random.nextFloat() * 0.78f
    val phase = random.nextFloat() * 6.28f
    val speed = 0.25f + random.nextFloat() * 0.6f
    val warm = random.nextFloat()
}

private val stars = List(190) { Star(it) }

private class Firefly(seed: Int) {
    private val random = java.util.Random(seed * 104729L + 11)
    val x = random.nextFloat()
    val y = random.nextFloat()
    val speed = (0.004f + random.nextFloat() * 0.01f) * if (random.nextBoolean()) 1 else -1
    val phase = random.nextFloat() * 6.28f
    val blink = 0.35f + random.nextFloat() * 0.5f
}

private val fireflies = List(16) { Firefly(it) }

/** One silhouette of hills, made once for a size; trees stand on the nearest. */
private fun hills(w: Float, h: Float, base: Float, amp: Float, freq: Float, phase: Float, trees: Boolean, density: Float): Path {
    val margin = 40f * density
    val path = Path()
    // Past the bottom and the sides, so the parallax never shows sky under them.
    path.moveTo(-margin, h + margin)
    val steps = 64
    fun ridge(x: Float): Float {
        val u = x / w
        return base - amp * (0.55f * sin(u * PI.toFloat() * 2f * freq + phase) + 0.3f * sin(u * PI.toFloat() * 5.1f * freq + phase * 1.7f) + 0.15f * sin(u * PI.toFloat() * 11.3f * freq + phase * 0.6f))
    }
    for (i in 0..steps) {
        val x = -margin + (w + 2 * margin) * i / steps
        path.lineTo(x, ridge(x))
    }
    path.lineTo(w + margin, h + margin)
    path.close()
    if (trees) {
        val random = java.util.Random(42)
        var x = -margin + random.nextFloat() * 30f * density
        while (x < w + margin) {
            val height = (14f + random.nextFloat() * 22f) * density
            val width = height * (0.32f + random.nextFloat() * 0.1f)
            val foot = ridge(x) + 4f * density
            // A conifer: three stacked layers.
            for (layer in 0 until 3) {
                val layerTop = foot - height + layer * height * 0.22f
                val layerBottom = foot - height * (0.45f - layer * 0.2f)
                val half = width * (0.55f + layer * 0.25f) / 2f
                path.moveTo(x, layerTop)
                path.lineTo(x + half, layerBottom)
                path.lineTo(x - half, layerBottom)
                path.close()
            }
            path.addRect(Rect(x - width * 0.06f, foot - height * 0.3f, x + width * 0.06f, foot + 2f * density))
            x += if (random.nextFloat() < 0.35f) width * (0.7f + random.nextFloat()) else (40f + random.nextFloat() * 120f) * density
        }
    }
    return path
}

private class Hills(val size: Size, density: Float) {
    private val w = size.width
    private val h = size.height
    val far = hills(w, h, h * (HORIZON - 0.012f), h * 0.05f, 1.3f, 0.7f, false, density)
    val mid = hills(w, h, h * (HORIZON + 0.035f), h * 0.04f, 1.8f, 2.9f, false, density)
    val near = hills(w, h, h * (HORIZON + 0.1f), h * 0.035f, 1.1f, 4.4f, true, density)
}

private var hillCache: Hills? = null

private fun hillsFor(size: Size, density: Float): Hills = hillCache?.takeIf { it.size == size } ?: Hills(size, density).also { hillCache = it }

private var crescentCache: Pair<Float, Path>? = null

/** The moon's crescent around (0, 0), made once for a radius. */
private fun crescent(radius: Float): Path = crescentCache?.takeIf { it.first == radius }?.second ?: Path().apply {
    val disc = Path().apply { addOval(Rect(Offset.Zero, radius)) }
    val shadow = Path().apply { addOval(Rect(Offset(radius * 0.42f, -radius * 0.16f), radius * 0.96f)) }
    op(disc, shadow, PathOperation.Difference)
}.also { crescentCache = radius to it }

/** Everything in front of the sky: stars, a falling star now and then, the sun, the moon, hills, mist and fireflies. */
private fun DrawScope.drawScene(s: Scene) {
    val w = size.width
    val h = size.height
    val horizon = h * HORIZON
    val d = s.density
    val parallax = { depth: Float -> Offset(-s.tiltX * depth * 14f * d, s.tiltY * depth * 8f * d) }

    // Stars come out one by one as the light goes, twinkling slowly; the dawn takes them.
    val starLight = s.emerge * (1f - s.dawn)
    if (starLight > 0.01f) {
        val shift = parallax(0.25f)
        for (star in stars) {
            val out = smooth(star.threshold, star.threshold + 0.1f, s.night)
            if (out <= 0.01f) continue
            val twinkle = 0.6f + 0.4f * sin(s.t * star.speed + star.phase)
            val fadeLow = 1f - smooth(0.48f, 0.66f, star.y)
            val alpha = (out * twinkle * fadeLow * starLight).coerceIn(0f, 1f)
            if (alpha <= 0.01f) continue
            val center = Offset(star.x * w + shift.x, star.y * h + shift.y)
            val color = mix(Color(0xFFDDE7FF), Color(0xFFFFF1D6), star.warm)
            if (star.big) drawCircle(color.copy(alpha = alpha * 0.1f), star.radius * d * 2.6f, center)
            drawCircle(color.copy(alpha = alpha), star.radius * d, center)
        }
        // Now and then a falling star, faint and quick.
        val period = 47f
        val round = floor(s.t / period)
        val random = java.util.Random(round.toLong() * 31 + 7)
        val local = s.t - round * period - (6f + random.nextFloat() * 30f)
        if (local in 0f..1.3f && s.night > 0.5f) {
            val u = local / 1.3f
            val start = Offset(w * (0.1f + random.nextFloat() * 0.55f), h * (0.05f + random.nextFloat() * 0.22f))
            val dir = Offset(0.9f, 0.42f)
            val length = w * 0.32f
            val head = start + dir * (length * u)
            val tail = head - dir * (length * 0.3f)
            val alpha = sin(PI.toFloat() * u) * 0.8f * starLight
            drawLine(Brush.linearGradient(listOf(Color.Transparent, Color.White.copy(alpha = alpha)), tail, head), tail, head, 1.4f * d, StrokeCap.Round)
        }
    }

    // The sun sets behind the hills in the first part of the break.
    val sink = smooth(0f, 0.42f, s.night)
    val sunRadius = w * 0.085f
    if (sink < 1f || s.dawn > 0f) {
        val shift = parallax(0.5f)
        val sunCenter = Offset(w * 0.3f + shift.x, horizon - sunRadius * 0.2f + (sunRadius * 2.6f) * sink + shift.y)
        val halo = sunRadius * 5f
        drawCircle(Brush.radialGradient(listOf(Color(0xFFFF9A5A).copy(alpha = 0.5f * (1f - sink * 0.85f)), Color.Transparent), sunCenter, halo), halo, sunCenter)
        if (sink < 1f) drawCircle(Brush.verticalGradient(listOf(Color(0xFFFFE2A8), Color(0xFFFF7C4A)), sunCenter.y - sunRadius, sunCenter.y + sunRadius), sunRadius, sunCenter)
    }

    // The moon rises on the other side and stands high at the end.
    val rise = smooth(0.1f, 1f, s.night)
    if (rise > 0f) {
        val shift = parallax(0.4f)
        val moonRadius = w * 0.052f
        val climb = 1f - (1f - rise).pow(2.2f)
        val center = Offset(w * (0.8f - 0.06f * rise) + shift.x, horizon + moonRadius * 1.6f - (horizon + moonRadius * 1.6f - h * 0.28f) * climb + shift.y)
        val light = (1f - s.dawn * 0.7f) * s.emerge.coerceAtLeast(0.3f)
        // The glow comes from the lit edge; the dark side shows only a trace of earthshine.
        val lit = Offset(center.x - moonRadius * 0.45f, center.y + moonRadius * 0.1f)
        val halo = moonRadius * 6f
        drawCircle(Brush.radialGradient(listOf(Color(0xFFCFE0FF).copy(alpha = 0.2f * rise * light), Color.Transparent), lit, halo), halo, lit)
        drawCircle(Color(0xFFE9ECF5).copy(alpha = 0.025f * light), moonRadius, center)
        translate(center.x, center.y) { drawPath(crescent(moonRadius), Color(0xFFF6F3E6).copy(alpha = light)) }
    }

    // The hills: three layers, lighter far away, with a little parallax.
    val hills = hillsFor(size, d)
    val dawn = s.dawn * 0.55f
    val far = mix(mix(Color(0xFF4F3768), Color(0xFF151B36), s.night), Color(0xFF6E6F9C), dawn)
    val farFoot = mix(mix(Color(0xFF3A2852), Color(0xFF0D1128), s.night), Color(0xFF4E5280), dawn)
    val mid = mix(mix(Color(0xFF2C2045), Color(0xFF0B0E22), s.night), Color(0xFF3E4068), dawn)
    val near = mix(mix(Color(0xFF130E22), Color(0xFF04050C), s.night), Color(0xFF1E2140), dawn)
    parallax(0.55f).let { translate(it.x, it.y) { drawPath(hills.far, Brush.verticalGradient(listOf(far, farFoot), horizon - h * 0.07f, horizon + h * 0.05f)) } }
    // Mist drifting between the far and the near hills.
    for (i in 0 until 3) {
        val center = Offset(w * (0.2f + 0.33f * i) + sin(s.t * (0.02f + 0.007f * i) + i * 2f) * w * 0.08f, horizon + h * (0.012f + 0.01f * i))
        val radius = w * (0.45f + 0.08f * i)
        scale(1f, 0.09f, center) {
            drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.075f + 0.04f * s.dawn), Color.Transparent), center, radius), radius, center)
        }
    }
    parallax(0.75f).let { translate(it.x, it.y) { drawPath(hills.mid, mid) } }
    parallax(1f).let { translate(it.x, it.y) { drawPath(hills.near, near) } }

    // Fireflies over the near hills once it is dark.
    val glow = smooth(0.35f, 0.75f, s.night) * s.emerge * (1f - s.dawn)
    if (glow > 0.01f) {
        val shift = parallax(1.1f)
        for (fly in fireflies) {
            val x = ((fly.x + fly.speed * s.t) % 1f + 1f) % 1f * w + 10f * d * sin(s.t * 0.3f + fly.phase) + shift.x
            val y = horizon + h * (0.04f + 0.08f * fly.y) + 8f * d * sin(s.t * 0.45f + fly.phase * 2f) + shift.y
            val pulse = max(0f, sin(s.t * fly.blink + fly.phase)).pow(3f)
            val alpha = glow * pulse
            if (alpha <= 0.01f) continue
            val center = Offset(x, y)
            drawCircle(Brush.radialGradient(listOf(Color(0xFFE6FF9E).copy(alpha = alpha * 0.3f), Color.Transparent), center, 9f * d), 9f * d, center)
            drawCircle(Color(0xFFF4FFC8).copy(alpha = alpha * 0.9f), 1.4f * d, center)
        }
    }

    // At the end, the dawn: warm light from behind the hills.
    if (s.dawn > 0f) {
        val center = Offset(w * 0.5f, horizon + h * 0.02f)
        val radius = w * 1.1f
        drawCircle(Brush.radialGradient(listOf(Color(0xFFFFC98A).copy(alpha = 0.55f * s.dawn), Color.Transparent), center, radius), radius, center)
    }
}

/** The sky, nebula and aurora as one AGSL shader (Android 13 and later). */
@RequiresApi(33)
private class SkyShader {
    private val shader = RuntimeShader(SKY_AGSL)
    val brush = ShaderBrush(shader)

    fun set(size: Size, time: Float, night: Float, emerge: Float, dawn: Float, tiltX: Float, tiltY: Float, horizon: Float) {
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("time", time)
        shader.setFloatUniform("night", night)
        shader.setFloatUniform("emerge", emerge)
        shader.setFloatUniform("dawn", dawn)
        shader.setFloatUniform("tilt", tiltX, tiltY)
        shader.setFloatUniform("horizon", horizon)
    }
}

private const val SKY_AGSL = """
uniform float2 size;
uniform float time;
uniform float night;
uniform float emerge;
uniform float dawn;
uniform float2 tilt;
uniform float horizon;

float hash(float2 p) {
    float3 p3 = fract(float3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), u.x), mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), u.x), u.y);
}

float fbm(float2 p) {
    float v = 0.0;
    float a = 0.5;
    for (int i = 0; i < 3; i++) {
        v += a * noise(p);
        p = p * 2.03 + float2(1.7, 9.2);
        a *= 0.5;
    }
    return v;
}

float3 sky(float y, float n) {
    float3 top = mix(float3(0.122, 0.118, 0.322), float3(0.012, 0.016, 0.051), n);
    float3 mid = mix(float3(0.451, 0.251, 0.498), float3(0.035, 0.051, 0.141), n);
    float3 low = mix(float3(0.976, 0.561, 0.380), float3(0.090, 0.133, 0.271), n);
    float3 c = mix(top, mid, smoothstep(0.0, 0.62, y));
    return mix(c, low, smoothstep(0.55, 1.0, y));
}

half4 main(float2 frag) {
    float2 uv = frag / size;
    float aspect = size.x / size.y;
    float y = uv.y / horizon;
    float3 col = sky(y, night);

    // A faint nebula, drifting.
    float2 q = float2(uv.x * aspect, uv.y) * 2.2 + tilt * 0.03;
    float neb = fbm(q + float2(time * 0.004, -time * 0.002));
    float neb2 = fbm(q * 1.7 + float2(4.0, time * 0.003));
    float above = 1.0 - smoothstep(0.2, 0.95, y);
    col += (float3(0.30, 0.13, 0.42) * smoothstep(0.42, 0.85, neb) + float3(0.07, 0.15, 0.30) * smoothstep(0.5, 0.9, neb2)) * above * 0.5 * night * emerge;

    // The aurora: three curtains, bright at their foot, rays rising.
    float3 aurora = float3(0.0);
    float x = uv.x * aspect + tilt.x * 0.01;
    for (int k = 0; k < 3; k++) {
        float fk = float(k);
        float foot = 0.30 + 0.07 * fk + 0.05 * sin(x * (1.1 + 0.3 * fk) + time * (0.025 + 0.01 * fk) + fk * 2.1)
            + 0.07 * (fbm(float2(x * 1.3 + time * 0.012 * (1.0 + fk), fk * 3.7)) - 0.5);
        float d = foot - uv.y;
        float body = smoothstep(-0.03, 0.012, d) * exp(-max(d, 0.0) / (0.12 + 0.04 * fk));
        // Rays: light rising in strands from the foot, slowly shifting along it.
        float strands = noise(float2(x * 16.0 + time * 0.07 + fk * 5.0, uv.y * 0.7 - time * 0.01));
        float fine = noise(float2(x * 47.0 - time * 0.05 + fk * 11.0, uv.y * 1.2));
        float rays = 0.25 + 0.75 * pow(strands, 1.6) + 0.25 * fine;
        // A brighter seam along the foot of each curtain.
        float seam = 0.55 * exp(-abs(d) / 0.012);
        float3 c = mix(float3(0.27, 0.95, 0.71), float3(0.58, 0.36, 1.0), clamp(max(d, 0.0) / 0.16, 0.0, 1.0));
        aurora += c * (body * rays + seam * (0.6 + 0.4 * strands)) * (0.9 - 0.2 * fk);
    }
    col += aurora * emerge * smoothstep(0.12, 0.75, night) * 0.55;

    // The glow along the horizon: warm at dusk, cold at night.
    float glow = exp(-abs(y - 1.0) * 5.0);
    col += mix(float3(0.55, 0.25, 0.12), float3(0.04, 0.11, 0.17), night) * glow * 0.6;

    // The dawn when the break ends.
    float3 dawnSky = mix(float3(0.42, 0.52, 0.76), float3(1.0, 0.82, 0.63), smoothstep(0.15, 1.0, y));
    col = mix(col, dawnSky, dawn);
    return half4(half3(clamp(col, 0.0, 1.0)), 1.0);
}
"""
