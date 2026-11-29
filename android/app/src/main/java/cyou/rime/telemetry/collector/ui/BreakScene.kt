package cyou.rime.telemetry.collector.ui

import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import cyou.rime.telemetry.collector.BreakDrop
import cyou.rime.telemetry.collector.BreakPainting
import cyou.rime.telemetry.collector.BreakScreen
import kotlinx.coroutines.delay
import java.time.Instant
import kotlin.math.cos
import kotlin.math.sin

/** A button the break offers: Call, SMS or WhatsApp. */
class BreakAction(val label: String, val onClick: () -> Unit)

/**
 * The break screen's content, drawn in its own window over everything: the
 * painting, the word BREAK, the essentials and the small Urgent button.
 * First the screen fades to black over what was on it; when the break ends
 * everything fades away. It follows neither look: the page has its own dark
 * and the buttons are translucent over it.
 */
@Composable
fun BreakOverlay(actions: List<BreakAction>, onUrgent: () -> Unit, onGone: () -> Unit) {
    val span by BreakScreen.span
    val painting by BreakScreen.painting
    val leaving by BreakScreen.leaving
    val entranceMs = remember { BreakScreen.entrance.intValue }
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, tween(entranceMs, easing = CubicBezierEasing(0.4f, 0f, 0.6f, 1f))) }
    val leave = remember { Animatable(0f) }
    LaunchedEffect(leaving) {
        if (leaving) {
            leave.animateTo(1f, tween(LEAVE_MS, easing = LinearEasing))
            onGone()
        } else if (leave.value > 0f) leave.animateTo(0f, tween(700))
    }
    MaterialTheme(colorScheme = darkColorScheme()) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = enter.value * (1f - smooth(0f, 1f, leave.value)) }) {
            BreakDrops(span.first, span.second, painting, Modifier.fillMaxSize(), plain = BreakScreen.plain)
            // The word and the buttons come once the screen is dark, and go first.
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = smooth(0.55f, 1f, enter.value) * (1f - smooth(0f, 0.45f, leave.value)) }) {
                Text(
                    "BREAK", Modifier.align(Alignment.TopCenter).padding(top = 72.dp),
                    color = Ivory.copy(alpha = 0.55f), fontSize = 12.sp, letterSpacing = 0.4.em, fontWeight = FontWeight.Medium,
                )
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (action in actions) PillButton(action.label, Modifier.weight(1f)) { action.onClick() }
                    }
                    Spacer(Modifier.height(8.dp))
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
        transitionSpec = { fadeIn(tween(500, delayMillis = 100)) togetherWith fadeOut(tween(250)) },
        label = "urgent",
    ) { asking ->
        if (!asking) {
            Text(
                "Urgent",
                Modifier.clickable(role = Role.Button) { BreakScreen.confirming.value = true }.padding(horizontal = 22.dp, vertical = 14.dp),
                color = Ivory.copy(alpha = 0.45f), fontSize = 12.sp, letterSpacing = 0.08.em,
            )
        } else Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("End the break for something urgent? Distractions stay closed.", Modifier.padding(horizontal = 12.dp),
                color = Ivory.copy(alpha = 0.8f), fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 20.sp)
            Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton("Keep resting", Modifier.weight(1f), height = 46.dp) { BreakScreen.confirming.value = false }
                PillButton("End the break", Modifier.weight(1f), height = 46.dp) {
                    BreakScreen.confirming.value = false
                    onUrgent()
                }
            }
        }
    }
}

/** A translucent pill over the painting: a thin light edge, a little darker inside, a soft give when pressed. */
@Composable
private fun PillButton(text: String, modifier: Modifier = Modifier, height: Dp = 50.dp, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, spring(dampingRatio = 0.6f, stiffness = 600f), label = "press")
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier.height(height).graphicsLayer { scaleX = scale; scaleY = scale }
            .background(Color.Black.copy(alpha = 0.18f), shape)
            .border(1.dp, Color.White.copy(alpha = 0.35f), shape)
            .clickable(interaction, ripple(color = Ivory), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Ivory, fontSize = 15.sp, maxLines = 1)
    }
}

private const val LEAVE_MS = 2600

/** The page under the painting, and the text over it. */
private val Page = Color(0xFF0D0C11)
private val Ivory = Color(0xFFEFEAE2)

private fun smooth(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun seconds(from: Instant): Float = (System.currentTimeMillis() - from.toEpochMilli()) / 1000f

/**
 * The painting of a break from [from] to [to]: on the dark page with grain
 * and a vignette, [painting]'s drops land one after another and spread. The
 * drops follow the clock, not the screen, so the painting is the same when
 * it comes back after a call. The drops are soft, so they are drawn at a
 * quarter of the screen's resolution and enlarged: on Android 13 and later
 * as one AGSL shader, before that, or with [plain], as blurred paths. They
 * redraw about 30 times a second while one is spreading and 8 while they
 * only drift; the grain and the vignette are drawn once.
 */
@Composable
fun BreakDrops(from: Instant?, to: Instant?, painting: BreakPainting, modifier: Modifier = Modifier, plain: Boolean = false) {
    val total = if (from != null && to != null) (to.toEpochMilli() - from.toEpochMilli()) / 1000f else 300f
    val drops = remember(painting, total) { painting.drops(total) }
    // A break whose start is not known paints from when it is first shown.
    val shownAt = remember { Instant.now() }
    DropsPage(from ?: shownAt, drops, modifier, plain)
}

/** The dark page with [drops] landing on it, timed from [start]: the break's painting, and the welcome's one drop. */
@Composable
fun DropsPage(start: Instant, drops: List<BreakDrop>, modifier: Modifier = Modifier, plain: Boolean = false) {
    val clock = remember { mutableFloatStateOf(seconds(start)) }
    LaunchedEffect(drops, start) {
        while (true) {
            androidx.compose.runtime.withFrameMillis { }
            val now = seconds(start)
            clock.floatValue = now
            delay(if (drops.any { it.spreading(now) }) 33L else 125L)
        }
    }
    val shader = remember(plain) { if (!plain && Build.VERSION.SDK_INT >= 33) runCatching { DropShader() }.getOrNull() else null }
    val density = LocalDensity.current
    BoxWithConstraints(modifier.background(Page)) {
        val w = (constraints.maxWidth + SCALE - 1) / SCALE
        val h = (constraints.maxHeight + SCALE - 1) / SCALE
        Canvas(
            Modifier.size(with(density) { w.toDp() }, with(density) { h.toDp() }).graphicsLayer {
                scaleX = SCALE.toFloat()
                scaleY = SCALE.toFloat()
                transformOrigin = TransformOrigin(0f, 0f)
            },
        ) {
            val t = clock.floatValue
            if (shader != null && Build.VERSION.SDK_INT >= 33) {
                shader.set(size.width, size.height, t, drops)
                drawRect(shader.brush)
            } else drawPlainDrops(t, drops)
        }
        // The vignette and the grain do not change: this layer is drawn once.
        val grain = remember(density.density) { grainBrush(density.density) }
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.radialGradient(0.3125f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.5f),
                center = Offset(size.width / 2f, size.height * 0.45f), radius = size.height * 0.8f))
            drawRect(grain, blendMode = BlendMode.Overlay)
            drawRect(grain)
        }
    }
}

private const val SCALE = 4

/** The mock was drawn on a phone 200 pixels wide: its blur sizes are in those pixels. */
private const val MOCK_WIDTH = 200f

/** Fine film grain: grey noise, faint, in a tile repeated over the screen. */
private fun grainBrush(density: Float): ShaderBrush {
    val side = 256
    val random = java.util.Random(5)
    val pixels = IntArray(side * side) {
        val v = random.nextInt(256)
        (18 shl 24) or (v shl 16) or (v shl 8) or v
    }
    val bitmap = android.graphics.Bitmap.createBitmap(pixels, side, side, android.graphics.Bitmap.Config.ARGB_8888)
    val shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    val grainPx = (density * 0.6f).coerceAtLeast(1f)
    shader.setLocalMatrix(Matrix().apply { setScale(grainPx, grainPx) })
    return ShaderBrush(shader)
}

/** Where a drop's uneven edge lies at angle [th], as a share of its radius. */
private fun edge(drop: BreakDrop, th: Float, t: Float): Float =
    1f + 0.13f * sin(2f * th + drop.a0 + t * 0.04f) + 0.06f * sin(5f * th + drop.a1 - t * 0.03f) + 0.03f * sin(13f * th + drop.a2)

private val plainPath = android.graphics.Path()
private val plainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
private val blurs = HashMap<Int, BlurMaskFilter>()

/** A blur of standard deviation [sigma] pixels, as Skia turns a mask filter's radius into one. */
private fun blur(sigma: Float): BlurMaskFilter {
    val radius = ((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.5f)
    return blurs.getOrPut((radius * 2f).toInt()) { BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL) }
}

/** The drops as blurred paths, as the mock draws them: a fill, a denser rim and a bright heart. */
private fun DrawScope.drawPlainDrops(t: Float, drops: List<BreakDrop>) {
    val w = size.width
    val h = size.height
    val unit = w / MOCK_WIDTH
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        for (drop in drops) {
            val e = drop.spreadAt(t) ?: continue
            val cx = drop.x * w
            val cy = drop.y * h
            val radius = drop.radius * w * (0.05f + 0.95f * e)
            fun shape(r: Float, time: Float) {
                plainPath.reset()
                for (s in 0..72) {
                    val th = s / 72f * 6.2832f
                    val n = edge(drop, th, time)
                    val x = cx + cos(th) * r * n
                    val y = cy + sin(th) * r * n
                    if (s == 0) plainPath.moveTo(x, y) else plainPath.lineTo(x, y)
                }
                plainPath.close()
            }
            plainPaint.color = drop.color
            plainPaint.style = Paint.Style.FILL
            plainPaint.alpha = ((0.75f - 0.3f * e) * 255).toInt()
            plainPaint.maskFilter = blur((3f + 16f * e) * unit)
            shape(radius, t)
            native.drawPath(plainPath, plainPaint)
            plainPaint.style = Paint.Style.STROKE
            plainPaint.strokeWidth = 3f * unit
            plainPaint.alpha = (0.28f * (1f - 0.6f * e) * 255).toInt()
            plainPaint.maskFilter = blur((1.5f + 4f * e) * unit)
            shape(radius * 0.97f, t)
            native.drawPath(plainPath, plainPaint)
            val heart = 0.55f * (1f - e)
            if (heart > 0.01f) {
                plainPaint.style = Paint.Style.FILL
                plainPaint.color = android.graphics.Color.argb((heart * 255).toInt(), 0xFF, 0xF3, 0xE0)
                plainPaint.maskFilter = blur(4f * unit)
                shape(radius * 0.18f, t + 5f)
                native.drawPath(plainPath, plainPaint)
            }
        }
        plainPaint.maskFilter = null
    }
}

/** The drops as one AGSL shader (Android 13 and later): the same shapes as the paths, with soft edges worked out per pixel. */
@RequiresApi(33)
private class DropShader {
    private val shader = RuntimeShader(DROPS_AGSL)
    val brush = ShaderBrush(shader)
    private val geo = FloatArray(BreakPainting.MAX_DROPS * 4)
    private val ink = FloatArray(BreakPainting.MAX_DROPS * 4)
    private val turn = FloatArray(BreakPainting.MAX_DROPS * 4)

    fun set(width: Float, height: Float, t: Float, drops: List<BreakDrop>) {
        var count = 0
        for (drop in drops) {
            if (count >= BreakPainting.MAX_DROPS) break
            val e = drop.spreadAt(t) ?: continue
            val i = count * 4
            geo[i] = drop.x * width
            geo[i + 1] = drop.y * height
            geo[i + 2] = drop.radius * width * (0.05f + 0.95f * e)
            geo[i + 3] = e
            ink[i] = android.graphics.Color.red(drop.color) / 255f
            ink[i + 1] = android.graphics.Color.green(drop.color) / 255f
            ink[i + 2] = android.graphics.Color.blue(drop.color) / 255f
            ink[i + 3] = 1f
            turn[i] = drop.a0
            turn[i + 1] = drop.a1
            turn[i + 2] = drop.a2
            turn[i + 3] = 0f
            count++
        }
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("unit", width / MOCK_WIDTH)
        shader.setFloatUniform("time", t)
        shader.setFloatUniform("count", count.toFloat())
        shader.setFloatUniform("geo", geo)
        shader.setFloatUniform("ink", ink)
        shader.setFloatUniform("turn", turn)
    }
}

private const val DROPS_AGSL = """
uniform float2 size;
uniform float unit;
uniform float time;
uniform float count;
uniform float4 geo[24];
uniform float4 ink[24];
uniform float4 turn[24];

float edge(float th, float4 a, float t) {
    return 1.0 + 0.13 * sin(2.0 * th + a.x + t * 0.04) + 0.06 * sin(5.0 * th + a.y - t * 0.03) + 0.03 * sin(13.0 * th + a.z);
}

half4 main(float2 frag) {
    float3 col = float3(0.051, 0.047, 0.067);
    for (int i = 0; i < 24; i++) {
        if (float(i) >= count) { break; }
        float4 g = geo[i];
        float rad = g.z;
        float e = g.w;
        float2 p = frag - g.xy;
        float r = length(p);
        float blur = (3.0 + 16.0 * e) * unit;
        if (r < rad * 1.3 + 2.5 * blur + 6.0 * unit) {
            float th = atan(p.y, p.x);
            float4 a = turn[i];
            float3 c = ink[i].rgb;
            // The body: a blurred fill, its edge soft by about two blur widths.
            float bound = rad * edge(th, a, time);
            // A shape smaller than its blur stays faint, as a blurred small disc does.
            float body = (1.0 - smoothstep(-2.0 * blur, 2.0 * blur, r - bound)) * (1.0 - exp(-0.5 * (bound / blur) * (bound / blur)));
            col = mix(col, c, (0.75 - 0.3 * e) * body);
            // Pigment a little denser at the edge, early on: a blurred thin rim.
            float sigma = (1.5 + 4.0 * e) * unit;
            float k = (r - bound * 0.97) / sigma;
            float rim = exp(-0.5 * k * k) * min(1.0, 3.0 * unit / (2.5066 * sigma));
            col = mix(col, c, 0.28 * (1.0 - 0.6 * e) * rim);
            // The brighter heart as it lands.
            float heart = 0.55 * (1.0 - e);
            if (heart > 0.005) {
                float hb = 4.0 * unit;
                float hbound = rad * 0.18 * edge(th, a, time + 5.0);
                float small = 1.0 - exp(-0.5 * (hbound / hb) * (hbound / hb));
                col = mix(col, float3(1.0, 0.953, 0.878), heart * small * (1.0 - smoothstep(-2.0 * hb, 2.0 * hb, r - hbound)));
            }
        }
    }
    return half4(half3(col), 1.0);
}
"""
