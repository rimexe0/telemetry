package cyou.rime.telemetry.collector.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import cyou.rime.telemetry.collector.BudgetText
import cyou.rime.telemetry.collector.EarnQuestion
import cyou.rime.telemetry.collector.EarnSession
import cyou.rime.telemetry.collector.EarnState
import cyou.rime.telemetry.collector.EarnText
import java.time.Duration
import java.time.Instant
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** What the session screen does. */
class SessionHandlers(
    val close: () -> Unit,
    /** Ends the session and marks its task done for today. */
    val done: (EarnSession) -> Unit,
    /** Ends the session; kept in the overflow, never promoted. */
    val stop: (EarnSession) -> Unit,
    val answer: (Long, String) -> Unit,
)

private val Ink = Color(0xFF07080D)
private val Amber = Color(0xFFFFB86B)
private val Rose = Color(0xFFFF7A90)
private val Violet = Color(0xFF9B8CFF)
private val Teal = Color(0xFF6FE3D0)
private val Dusk = Color(0xFFFF9E6B)
private val Calm = Color(0xFF8FB8FF)

/**
 * The running pomodoro: a slow ring of light that fills as the work goes on,
 * with motes that rise from its middle at the start and settle when it ends.
 * In the wind-down the colours turn to dusk and the question comes up from
 * the bottom with what the session saw. Done marks the task done; Stop is
 * only in the overflow.
 */
@Composable
fun SessionScreen(earn: EarnState, session: EarnSession, question: EarnQuestion?, now: Instant, handlers: SessionHandlers) {
    BackHandler { handlers.close() }
    // The sky is always dark: light bar icons over it, whatever the look; the look's own come back after.
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        val window = (view.context as? android.app.Activity)?.window
        val bars = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        val status = bars?.isAppearanceLightStatusBars
        val navigation = bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            if (bars != null && status != null && navigation != null) {
                bars.isAppearanceLightStatusBars = status
                bars.isAppearanceLightNavigationBars = navigation
            }
        }
    }
    val task = EarnText.taskTitle(earn, session.taskId)
    // The motes rise once when the screen opens, and settle when the work ends.
    val entry = remember { Animatable(0f) }
    LaunchedEffect(Unit) { entry.animateTo(1f, tween(2600, easing = LinearOutSlowInEasing)) }
    val settle = remember { Animatable(if (session.resting) 1f else 0f) }
    LaunchedEffect(session.resting) { settle.animateTo(if (session.resting) 1f else 0f, tween(3800, easing = FastOutSlowInEasing)) }
    val warm = remember { Animatable(if (session.windDown) 1f else 0f) }
    LaunchedEffect(session.windDown) { warm.animateTo(if (session.windDown) 1f else 0f, tween(6000)) }
    // The clock reads the time itself, so it is right from the first frame.
    val clock by produceState(Instant.now()) {
        while (true) {
            value = Instant.now()
            kotlinx.coroutines.delay(250)
        }
    }
    val seconds by produceState(0f) {
        val first = androidx.compose.runtime.withFrameNanos { it }
        while (true) androidx.compose.runtime.withFrameNanos { value = (it - first) / 1_000_000_000f }
    }

    Box(Modifier.fillMaxSize().background(Ink)) {
        if (session.resting) {
            // The break's painting, as the break screen shows it over everything.
            val painting = remember(session.id, session.workEnd, session.drops) { cyou.rime.telemetry.collector.BreakPainting.of(session) }
            BreakDrops(session.workEnd, session.breakEnd, painting, Modifier.fillMaxSize())
        } else {
            Canvas(Modifier.fillMaxSize()) {
                val start = session.startedAt ?: now
                val end = session.workEnd ?: now
                val total = Duration.between(start, end).toMillis().coerceAtLeast(1).toFloat()
                val progress = ((System.currentTimeMillis() - start.toEpochMilli()) / total).coerceIn(0f, 1f)
                drawSession(seconds, progress, entry.value, settle.value, warm.value, session.open)
            }
        }
        Column(Modifier.fillMaxSize().windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing).padding(horizontal = 20.dp, vertical = 16.dp)) {
            TopBar(handlers, session)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Center(session, task, clock, entry.value)
            }
            if (session.working) {
                OutlinedButton(
                    onClick = { handlers.done(session) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics { contentDescription = "Done: $task is done for today" },
                    shape = RoundedCornerShape(26.dp),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = Color.White.copy(alpha = 0.06f), contentColor = Color.White),
                ) {
                    Text("Done", style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp, letterSpacing = 0.06.em))
                }
            }
        }
        // The question: in the wind-down, or for the last session at the start of this one. Never in a break.
        val asked = when {
            session.resting -> null
            question != null -> question
            session.windDown && session.id > 0 -> EarnQuestion(session.id, task, emptyList(), null)
            else -> null
        }
        QuestionSheet(asked, handlers)
    }
}

@Composable
private fun TopBar(handlers: SessionHandlers, session: EarnSession) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = handlers.close, colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White.copy(alpha = 0.7f))) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }
        Box(Modifier.weight(1f))
        if (!session.resting) Box {
            IconButton(onClick = { menu = true }, colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White.copy(alpha = 0.5f))) {
                Icon(Icons.Filled.MoreVert, contentDescription = "More")
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("Stop") }, onClick = {
                    menu = false
                    handlers.stop(session)
                })
            }
        }
    }
}

@Composable
private fun Center(session: EarnSession, task: String, now: Instant, entry: Float) {
    val alpha = entry.coerceIn(0f, 1f)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val label = when {
            session.resting -> ""
            session.windDown -> "WINDING DOWN"
            session.working -> if (session.half) "HALF A POMODORO" else if (session.number > 0) "POMODORO ${session.number}" else "POMODORO"
            session.kind == "free" -> "FREE TIME"
            else -> "OPEN${if (session.grayscale) " · GRAYSCALE" else ""}"
        }
        if (label.isNotEmpty()) Text(label, color = Color.White.copy(alpha = 0.55f * alpha), style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.5.sp, letterSpacing = 0.3.em))
        if (!session.resting) {
            Text(EarnText.clock(session.workEnd, now), Modifier.padding(top = 10.dp),
                style = TextStyle(color = Color.White.copy(alpha = alpha), fontSize = 64.sp, fontWeight = FontWeight.ExtraLight, letterSpacing = (-0.02).em))
            if (task.isNotBlank()) Text(task, Modifier.padding(top = 6.dp),
                style = TextStyle(color = Color.White.copy(alpha = 0.8f * alpha), fontSize = 17.sp, fontWeight = FontWeight.Light))
        }
    }
}

/** The sheet with "Was this for <task>?", what the session saw, and its insights. */
@Composable
private fun BoxScope.QuestionSheet(question: EarnQuestion?, handlers: SessionHandlers) {
    var answered by remember { mutableStateOf<Long?>(null) }
    val shown = question != null && answered != question.sessionId
    AnimatedVisibility(
        shown,
        Modifier.align(Alignment.BottomCenter),
        enter = slideInVertically(tween(900, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(900)),
        exit = slideOutVertically(tween(600)) { it } + fadeOut(tween(600)),
    ) {
        val asked = question ?: return@AnimatedVisibility
        val sheet = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
        Surface(Modifier.fillMaxWidth(), shape = sheet, color = Color(0xF2151622), contentColor = Color.White) { Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.navigationBars)
                .padding(horizontal = 22.dp, vertical = 20.dp),
        ) {
            Text("Was this for ${asked.task.ifBlank { "the task" }}?", style = TextStyle(color = Color.White, fontSize = 19.sp))
            val insights = asked.insights
            val items = insights?.items?.ifEmpty { null } ?: asked.seen
            if (items.isNotEmpty()) {
                Text("WHAT THIS SESSION SAW", Modifier.padding(top = 14.dp, bottom = 6.dp), color = Color.White.copy(alpha = 0.5f),
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.5.sp, letterSpacing = 0.2.em))
                val most = items.maxOf { it.minutes }.coerceAtLeast(1.0)
                items.take(5).forEach { item ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.name, Modifier.weight(1f), style = TextStyle(color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp), maxLines = 1)
                        LinearProgressIndicator(
                            progress = { (item.minutes / most).toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier.weight(0.6f).padding(horizontal = 8.dp).height(4.dp),
                            color = if (item.onTask == false) Dusk else Teal,
                            trackColor = Color.White.copy(alpha = 0.1f),
                            strokeCap = if (isPanel()) StrokeCap.Butt else StrokeCap.Round,
                            gapSize = 0.dp,
                            drawStopIndicator = {},
                        )
                        Text(BudgetText.minutes(item.minutes), style = TextStyle(color = Color.White.copy(alpha = 0.6f), fontSize = 12.5.sp, fontFamily = FontFamily.Monospace))
                    }
                }
            }
            if (insights != null) {
                val lines = listOfNotNull(
                    insights.shareOnTask?.let { "${(it * 100).toInt()}% on what this task usually uses" },
                    insights.coveredAttempts.takeIf { it > 0 }?.let { "$it distraction${if (it == 1) "" else "s"} covered" },
                    insights.distractionMinutes.takeIf { it >= 1 }?.let { "${BudgetText.minutes(it)} on distractions" },
                    "Nothing was recorded for this session.".takeIf { insights.missing },
                    insights.rabbitHole?.let { "Rabbit hole? ${it.name}${if (it.minutes > 0) " · ${BudgetText.minutes(it.minutes)}" else ""}" },
                )
                lines.forEach { Text(it, Modifier.padding(top = 6.dp), style = TextStyle(color = Color.White.copy(alpha = 0.7f), fontSize = 13.5.sp)) }
            }
            Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((word, value) in listOf("Yes" to "yes", "Partly" to "partly", "No" to "no")) {
                    FilledTonalButton(
                        onClick = {
                            answered = asked.sessionId
                            handlers.answer(asked.sessionId, value)
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                        shape = RoundedCornerShape(23.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color.White.copy(alpha = if (value == "yes") 0.16f else 0.07f), contentColor = Color.White),
                    ) { Text(word, style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp)) }
                }
            }
        } }
    }
}

/** One mote: where it orbits, how fast, how big, and which way it falls when the work ends. */
private class Mote(seed: Int) {
    private val random = java.util.Random(seed * 104729L + 17)
    val angle = random.nextFloat() * 2 * PI.toFloat()
    val speed = (0.012f + random.nextFloat() * 0.035f) * if (random.nextBoolean()) 1 else -1
    val orbit = 0.78f + random.nextFloat() * 0.62f
    val wobble = random.nextFloat() * 6.28f
    val size = 0.8f + random.nextFloat() * 2.2f
    val fall = 0.35f + random.nextFloat() * 0.65f
    val hue = random.nextFloat()
}

private val motes = List(56) { Mote(it) }

private fun DrawScope.drawSession(seconds: Float, progress: Float, entry: Float, settle: Float, warm: Float, open: Boolean) {
    val w = size.width
    val h = size.height
    val center = Offset(w / 2, h * 0.44f)
    val radius = minOf(w, h) * 0.36f
    val breathe = 1f + 0.018f * sin(seconds * 2 * PI.toFloat() / 9f)
    val first = if (open) Teal else lerp(Amber, Dusk, warm)
    val second = if (open) Calm else lerp(Rose, Color(0xFFFF6F61), warm)
    val third = if (open) Violet else lerp(Violet, Color(0xFFB36BFF), warm)

    // Aurora: two soft lights drifting very slowly behind the ring.
    val a = Offset(center.x + cos(seconds * 0.045f) * w * 0.28f, center.y + sin(seconds * 0.038f) * h * 0.16f)
    val b = Offset(center.x + cos(seconds * 0.031f + 2.4f) * w * 0.3f, center.y + sin(seconds * 0.05f + 1.1f) * h * 0.2f)
    drawCircle(Brush.radialGradient(listOf(first.copy(alpha = 0.22f * entry), Color.Transparent), a, w * 0.75f), w * 0.75f, a)
    drawCircle(Brush.radialGradient(listOf(third.copy(alpha = 0.2f * entry), Color.Transparent), b, w * 0.8f), w * 0.8f, b)

    val ring = radius * breathe
    val stroke = 5.dp.toPx()
    drawCircle(Color.White.copy(alpha = 0.07f), ring, center, style = Stroke(1.5.dp.toPx()))
    val sweep = 360f * progress * entry
    val turn = seconds * 3f
    val topLeft = Offset(center.x - ring, center.y - ring)
    val arcSize = Size(ring * 2, ring * 2)
    val brush = Brush.sweepGradient(listOf(first, second, third, first), center)
    rotate(turn, center) {
        // A soft glow under the line: the same arc, wider and fainter.
        for ((width, alpha) in listOf(26f to 0.05f, 16f to 0.09f, 9f to 0.16f)) {
            drawArc(brush, -90f - turn, sweep, false, topLeft, arcSize, alpha = alpha * (1f - settle * 0.6f), style = Stroke(width.dp.toPx(), cap = StrokeCap.Round))
        }
        drawArc(brush, -90f - turn, sweep, false, topLeft, arcSize, alpha = 1f - settle * 0.5f, style = Stroke(stroke, cap = StrokeCap.Round))
    }
    // The bright head of the line.
    val headAngle = Math.toRadians((-90f + sweep).toDouble())
    val head = Offset(center.x + ring * cos(headAngle).toFloat(), center.y + ring * sin(headAngle).toFloat())
    if (sweep > 0.5f) {
        drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f * entry), Color.Transparent), head, 22.dp.toPx()), 22.dp.toPx(), head)
        drawCircle(Color.White.copy(alpha = 0.95f * entry), 3.dp.toPx(), head)
    }

    // Motes: rise from the middle at the start, orbit slowly, settle downwards at the end.
    val rise = entry
    for (mote in motes) {
        val angle = mote.angle + mote.speed * seconds
        val r = ring * mote.orbit * rise + 6.dp.toPx() * sin(seconds * 0.4f + mote.wobble)
        var x = center.x + r * cos(angle)
        var y = center.y + r * sin(angle)
        val fallen = settle * settle
        y += (h * 0.92f - y) * fallen * mote.fall
        x += (mote.hue - 0.5f) * w * 0.25f * fallen
        val twinkle = 0.55f + 0.45f * sin(seconds * 0.8f + mote.wobble)
        val color = lerp(first, third, mote.hue)
        val alpha = (twinkle * rise * (1f - fallen * 0.55f)).coerceIn(0f, 1f)
        drawCircle(color.copy(alpha = alpha * 0.25f), mote.size.dp.toPx() * 3.2f, Offset(x, y))
        drawCircle(color.copy(alpha = alpha), mote.size.dp.toPx(), Offset(x, y))
    }
}
