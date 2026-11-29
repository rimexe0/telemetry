package cyou.rime.telemetry.collector.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cyou.rime.telemetry.collector.BudgetText
import cyou.rime.telemetry.collector.EarnSession
import cyou.rime.telemetry.collector.EarnState
import cyou.rime.telemetry.collector.EarnTask
import cyou.rime.telemetry.collector.EarnText
import java.time.Instant

/** What the earn cards on Today (and in the bubble) do. */
class EarnHandlers(
    val start: (Long) -> Unit,
    val openWindow: () -> Unit,
    val openSession: () -> Unit,
    val recovery: (String) -> Unit,
    val editTasks: () -> Unit,
    val plan: () -> Unit,
    val review: () -> Unit,
)

/** A big square button, filled when it is the one thing to do. */
@Composable
fun BigButton(text: String, modifier: Modifier = Modifier, filled: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = panelColors()
    val back = if (!enabled) colors.soft else if (filled) colors.fg else colors.panel
    val front = if (!enabled) colors.muted else if (filled) colors.bg else colors.fg
    Box(
        modifier.fillMaxWidth().heightIn(min = 48.dp).background(back).border(1.dp, if (enabled) colors.fg else colors.line)
            .semantics { contentDescription = text }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        PText(text, color = front, size = 15.sp, weight = FontWeight.Bold)
    }
}

/**
 * A task's three levels as three thirds, each filled once reached and the
 * current one filled as far as the way to it goes. It shows levels, not time.
 */
@Composable
fun LevelBar(task: EarnTask, modifier: Modifier = Modifier, height: Float = 10f) {
    val colors = panelColors()
    val share = EarnText.levelShare(task)
    Canvas(modifier.fillMaxWidth().height(height.dp).semantics { contentDescription = "Level ${task.level} of 3" }) {
        val gap = 4.dp.toPx()
        val width = (size.width - gap * 2) / 3
        for (index in 0 until 3) {
            val left = index * (width + gap)
            val fill = ((share * 3) - index).coerceIn(0f, 1f)
            drawRect(colors.soft, Offset(left, 0f), Size(width, size.height))
            if (fill > 0f) drawRect(if (task.done) colors.done else colors.fg, Offset(left, 0f), Size(width * fill, size.height))
            drawRect(colors.line, Offset(left, 0f), Size(width, size.height), style = Stroke(1.dp.toPx()))
        }
    }
}

/** The running session as one line over Today: tap to open it. */
@Composable
fun SessionStrip(earn: EarnState, session: EarnSession, now: Instant, onOpen: () -> Unit) {
    val colors = panelColors()
    val task = EarnText.taskTitle(earn, session.taskId)
    val (label, end) = when {
        session.resting -> "BREAK" to session.breakEnd
        session.windDown -> "WINDING DOWN" to session.workEnd
        session.working -> (if (session.half) "HALF POMODORO" else "POMODORO") to session.workEnd
        else -> (if (session.kind == "free") "FREE TIME" else "OPEN") to session.workEnd
    }
    Row(
        Modifier.fillMaxWidth().padding(bottom = 12.dp).background(colors.fg).tapRow("$label $task, open") { onOpen() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            PText(label, color = colors.bg, size = 11.5.sp, weight = FontWeight.Bold)
            if (task.isNotBlank() && !session.resting) PText(task, color = colors.bg, size = 15.sp)
        }
        if (!session.resting) PText(EarnText.clock(end, now), color = colors.bg, size = 20.sp, weight = FontWeight.Bold)
        PText("  ›", color = colors.bg, size = 18.sp)
    }
}

/** Today's tasks with their levels, and a Start for each. */
@Composable
fun TasksCard(earn: EarnState, now: Instant, handlers: EarnHandlers, waiting: Boolean = false) {
    val colors = panelColors()
    PanelCard("Tasks", action = {
        Row {
            TinyAction("Plan", handlers.plan)
            TinyAction("Edit", handlers.editTasks)
        }
    }) {
        if (!earn.confirmed) {
            Row(Modifier.tapRow("Today's plan is a suggestion. Confirm") { handlers.plan() }.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Small("Today's plan is a suggestion · ", Modifier.weight(1f, fill = false))
                PText("Confirm ›", size = 12.5.sp, weight = FontWeight.Bold)
            }
        }
        if (earn.dead) Small("Dead day: tasks at their minimum.", Modifier.padding(top = 4.dp))
        val session = earn.session
        if (earn.tasks.isEmpty()) {
            if (waiting) PlaceholderLines(2) else {
                Small("No tasks in today's plan.", Modifier.padding(top = 6.dp))
                Row(Modifier.tapRow("Plan today") { handlers.plan() }) { PText("Plan today ›", Modifier.padding(top = 10.dp), size = 15.sp) }
            }
        }
        earn.tasks.forEachIndexed { index, task ->
            val last = index == earn.tasks.lastIndex
            Column(
                Modifier.fillMaxWidth().drawBehind {
                    if (!last) drawRect(colors.line, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx()))
                }.padding(top = 10.dp, bottom = if (last) 2.dp else 12.dp),
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    PText(task.title, Modifier.weight(1f), color = if (task.done) colors.muted else colors.fg, size = 16.sp, weight = FontWeight.Bold)
                    if (task.goal.isNotBlank()) Small(task.goal)
                }
                Gap(8.dp)
                LevelBar(task)
                Small(EarnText.nextUnlock(task, earn.settings), Modifier.padding(top = 6.dp, bottom = 8.dp), color = if (task.done) colors.muted else colors.fg)
                when {
                    task.done -> {}
                    session != null && session.taskId == task.id && session.working ->
                        BigButton("Running · ${EarnText.clock(session.workEnd, now)} ›", onClick = handlers.openSession)
                    session != null -> BigButton("Start", filled = false, enabled = false) {}
                    else -> BigButton("Start") { handlers.start(task.id) }
                }
            }
        }
    }
}

/** The gate, the bank with its Open, free mode, and a dead day's calm things. */
@Composable
fun DistractionsCard(earn: EarnState, now: Instant, handlers: EarnHandlers) {
    val colors = panelColors()
    val session = earn.session
    PanelCard("Distractions", if (earn.free) "free until bedtime" else "") {
        when {
            session != null && session.open -> {
                PText(if (session.kind == "free") "Free time" else "Open", Modifier.padding(top = 6.dp), size = 16.sp)
                Small("${EarnText.clock(session.workEnd, now)} until the break${if (session.grayscale) " · grayscale" else ""}")
            }
            earn.free -> {
                PText("Everything is done.", Modifier.padding(top = 6.dp), size = 16.sp)
                Small("Distractions are free until bedtime, with breaks between.")
            }
            else -> {
                EarnText.gate(earn.gate, earn.dead)?.let { PText(it, Modifier.padding(top = 6.dp, bottom = 6.dp), size = 14.5.sp) }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    PText(EarnText.bank(earn.bank), Modifier.weight(1f), size = 18.sp, weight = FontWeight.Bold)
                    val can = session == null && (earn.canOpen ?: (earn.gate.met && earn.bank.total >= 1.0))
                    BigButton("Open", Modifier.width(110.dp), enabled = can, onClick = handlers.openWindow)
                }
                if (earn.canOpen == false && earn.gate.met && earn.openReason.isNotBlank() && session == null) Small(earn.openReason, Modifier.padding(top = 4.dp))
                earn.bank.expires.firstOrNull { it.at != null && it.at.isAfter(now) }?.let {
                    Small("${BudgetText.minutes(it.minutes)} of it until ${BudgetText.clock(it.at!!, java.time.ZoneId.systemDefault())}", Modifier.padding(top = 4.dp))
                }
            }
        }
        if (earn.dead && earn.recovery.isNotEmpty()) {
            Small("Each calm thing opens a short grayscale window.", Modifier.padding(top = 10.dp))
            earn.recovery.forEach { item ->
                Row(
                    Modifier.tapRow("${item.item}, ${if (item.done) "done" else "not done"}", enabled = !item.done) { handlers.recovery(item.item) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SquareCheck(item.done, !item.done)
                    PText(item.item, color = if (item.done) colors.muted else colors.fg, size = 15.sp)
                }
            }
        }
    }
}

/** The earn part of Today: the running session, tasks, distractions, and the evening review. */
@Composable
fun EarnToday(earn: EarnState, now: Instant, handlers: EarnHandlers, eveningReview: Boolean, waiting: Boolean = false) {
    earn.session?.let { SessionStrip(earn, it, now, handlers.openSession) }
    TasksCard(earn, now, handlers, waiting)
    DistractionsCard(earn, now, handlers)
    if (eveningReview) {
        Row(Modifier.tapRow("Review the day and plan tomorrow") { handlers.review() }.padding(bottom = 12.dp)) {
            PText("Review the day · plan tomorrow ›", size = 15.sp)
        }
    }
}
