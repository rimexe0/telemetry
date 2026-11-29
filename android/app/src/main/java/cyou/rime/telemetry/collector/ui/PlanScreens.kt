package cyou.rime.telemetry.collector.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cyou.rime.telemetry.collector.BudgetText
import cyou.rime.telemetry.collector.EarnDay
import cyou.rime.telemetry.collector.EarnPlan
import cyou.rime.telemetry.collector.EarnPlans
import cyou.rime.telemetry.collector.GoalDef
import cyou.rime.telemetry.collector.PlanItem
import cyou.rime.telemetry.collector.TaskDef
import org.json.JSONArray
import org.json.JSONObject

/** A page with the panel's gutter that scrolls. */
@Composable
fun AppScroll(content: @Composable () -> Unit) {
    val colors = panelColors()
    Column(Modifier.fillMaxSize().background(colors.bg).verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 24.dp)) {
        content()
    }
}

/** A row with a label on the left and a switch-like box on the right. */
@Composable
fun ToggleRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.tapRow("$label, ${if (on) "on" else "off"}") { onChange(!on) }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SquareCheck(on, true)
        PText(label, size = 15.sp)
    }
}

/**
 * The plan: in the evening the day's facts, then tomorrow's plan prefilled;
 * in the morning today's plan. One tap saves it. Each task has a slider
 * from its lowest offered target to its maximum; the minimum shows only on a
 * dead day. Back closes it; it never blocks.
 */
@Composable
fun PlanScreen(
    title: String,
    dayLabel: String,
    review: EarnDay?,
    reviewLabel: String,
    initial: EarnPlan,
    tasks: List<TaskDef>,
    saveLabel: String,
    onSave: (EarnPlan) -> Unit,
    onClose: () -> Unit,
    onEditTasks: () -> Unit,
) = AppScroll {
    val colors = panelColors()
    var plan by remember(initial) { mutableStateOf(initial) }
    val byId = tasks.associateBy { it.id }
    BackWord("‹ Back", onClose)
    PageHead(title, dayLabel)
    if (review != null) ReviewCard(review, reviewLabel)
    PanelCard(if (review != null) "Tomorrow" else "Today's plan", action = { TinyAction("Tasks", onEditTasks) }) {
        if (initial.suggested && !initial.confirmed) Small("Suggested from your tasks. Change anything, then save.", Modifier.padding(top = 4.dp))
        ToggleRow("Dead day (rest and recover)", plan.dead) { plan = EarnPlans.withDead(plan, tasks, it) }
        plan.items.forEach { item ->
            val task = byId[item.taskId] ?: return@forEach
            val range = EarnPlans.range(task, plan.dead)
            Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    PText(task.title, Modifier.weight(1f), size = 15.sp, weight = FontWeight.Bold)
                    PText(BudgetText.minutes(item.minutes.toDouble()), size = 15.sp)
                    Small("  ✕", Modifier.clickable(role = Role.Button) { plan = plan.copy(items = plan.items.filter { it.taskId != task.id }) }.padding(4.dp))
                }
                if (range.last > range.first) Slider(
                    value = item.minutes.toFloat().coerceIn(range.first.toFloat(), range.last.toFloat()),
                    onValueChange = { value ->
                        val minutes = EarnPlans.snap(value, range)
                        plan = plan.copy(items = plan.items.map { if (it.taskId == task.id) it.copy(minutes = minutes) else it })
                    },
                    valueRange = range.first.toFloat()..range.last.toFloat(),
                    colors = SliderDefaults.colors(thumbColor = colors.fg, activeTrackColor = colors.fg, inactiveTrackColor = colors.soft),
                )
            }
        }
        val missing = tasks.filter { task -> !task.archived && plan.items.none { it.taskId == task.id } }
        if (missing.isNotEmpty()) {
            Small("Add", Modifier.padding(top = 12.dp))
            missing.forEach { task ->
                Row(Modifier.tapRow("Add ${task.title}") {
                    val minutes = EarnPlans.clamp(task.defaultMinutes.takeIf { it > 0 } ?: task.maxMinutes, task, plan.dead).let { if (plan.dead) task.minMinutes else it }
                    plan = plan.copy(items = plan.items + PlanItem(task.id, minutes))
                }) { PText("+ ${task.title}", size = 15.sp, color = colors.muted) }
            }
        }
        if (tasks.isEmpty()) Small("No tasks yet. Add them under Tasks.", Modifier.padding(top = 8.dp))
    }
    BigButton(saveLabel, enabled = plan.items.isNotEmpty() || plan.dead) { onSave(plan) }
}

/** The day's facts for the evening review. */
@Composable
private fun ReviewCard(day: EarnDay, label: String) {
    PanelCard(label) {
        val state = day.state
        state?.tasks?.forEach { task ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                PText(task.title, Modifier.weight(1f), size = 14.5.sp)
                Small(if (task.done) "done" else "level ${task.level} of 3 · ${BudgetText.minutes(task.worked)}")
            }
            LevelBar(task, Modifier.padding(top = 4.dp), height = 6f)
        }
        val facts = listOfNotNull(
            day.sessions.count { it.kind == "work" }.takeIf { day.sessions.isNotEmpty() }?.let { count ->
                "$count pomodoro${if (count == 1) "" else "s"} · ${BudgetText.minutes(day.sessions.filter { it.kind == "work" }.sumOf { it.minutes })}"
            },
            day.answers.filterValues { it > 0 }.takeIf { it.isNotEmpty() }?.entries?.joinToString(" · ") { (answer, count) ->
                "$count ${if (answer == "unanswered") "not answered" else answer}"
            } ?: day.sessions.count { it.answer == "yes" }.takeIf { it > 0 }?.let { "$it answered yes" },
            if (day.habitsDone != null && day.habitsTotal != null) "Habits ${day.habitsDone} of ${day.habitsTotal}" else null,
            day.distractionMinutes?.let { "Distractions ${BudgetText.minutes(it)}" },
            day.breaksTaken?.let { taken -> "$taken break${if (taken == 1) "" else "s"}" + (day.breaksUrgent?.takeIf { it > 0 }?.let { ", $it ended as urgent" } ?: "") },
        )
        facts.forEach { Small(it, Modifier.padding(top = 6.dp)) }
        if (day.unanswered.isNotEmpty()) Small("${day.unanswered.size} session${if (day.unanswered.size == 1) "" else "s"} not answered yet.", Modifier.padding(top = 6.dp))
        day.insight?.let { insight ->
            Row(Modifier.padding(top = 10.dp)) {
                Box(Modifier.width(3.dp).heightIn(min = 18.dp).background(panelColors().fg))
                PText(insight, Modifier.padding(start = 8.dp), size = 13.5.sp)
            }
        }
        if (state == null && facts.isEmpty()) PlaceholderLines(3)
    }
}

/** An underlined action word at the top of a page. */
@Composable
fun BackWord(text: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 40.dp).clickable(role = Role.Button, onClick = onClick).padding(end = 12.dp, top = 6.dp, bottom = 6.dp)) {
        PText(text, size = 14.sp, color = panelColors().muted)
    }
}

/** What the tasks screen changes, each saved on the phone at once and sent when it can be. */
class TaskEditing(
    val addGoal: (String) -> Unit,
    val changeGoal: (Long, JSONObject) -> Unit,
    val addTask: (TaskDef) -> Unit,
    val changeTask: (Long, JSONObject) -> Unit,
)

private val kinds = listOf(TaskDef.REPEATING to "Repeating", TaskDef.PROGRESSING to "Ongoing", TaskDef.ONE_OFF to "Once")
private val dayNames = listOf(1 to "M", 2 to "T", 3 to "W", 4 to "T", 5 to "F", 6 to "S", 0 to "S")

/**
 * Goals and tasks, simple by default: a name, its goal, how often, and the
 * usual minutes. The rest of the numbers are under Advanced.
 */
@Composable
fun TasksScreen(goals: List<GoalDef>, tasks: List<TaskDef>, notice: String?, editing: TaskEditing, onClose: () -> Unit) = AppScroll {
    val colors = panelColors()
    BackWord("‹ Today", onClose)
    PageHead("Tasks")
    if (notice != null) Small(notice, Modifier.padding(bottom = 8.dp))
    var open by remember { mutableStateOf<Long?>(null) }
    var adding by remember { mutableStateOf(false) }
    PanelCard("Tasks") {
        tasks.filter { !it.archived }.sortedWith(compareBy({ it.position }, { it.id })).forEach { task ->
            if (open == task.id) {
                TaskEditor(task, goals, onCancel = { open = null }, onSave = { changed ->
                    open = null
                    val change = diff(task, changed)
                    if (change.length() > 0) editing.changeTask(task.id, change)
                }, onRemove = {
                    open = null
                    editing.changeTask(task.id, JSONObject().put("archived", true))
                })
            } else {
                Column(Modifier.tapRow("Edit ${task.title}") { open = task.id }.padding(vertical = 8.dp)) {
                    PText(task.title, size = 15.sp, weight = FontWeight.Bold)
                    Small(summary(task, goals))
                }
            }
        }
        if (adding) {
            TaskEditor(newTask(tasks), goals, onCancel = { adding = false }, onSave = {
                adding = false
                if (it.title.isNotBlank()) editing.addTask(it)
            }, onRemove = null)
        } else Row(Modifier.tapRow("Add a task") { adding = true }) { PText("+ Add a task", Modifier.padding(top = 10.dp), size = 15.sp, color = colors.muted) }
    }
    PanelCard("Goals") {
        var newGoal by remember { mutableStateOf("") }
        goals.filter { !it.archived }.forEach { goal ->
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                PText(goal.title, Modifier.weight(1f), size = 15.sp)
                val serves = goal.serves.mapNotNull { id -> goals.firstOrNull { it.id == id }?.title }
                if (serves.isNotEmpty()) Small("→ " + serves.joinToString(", "))
                Small("  ✕", Modifier.clickable(role = Role.Button) { editing.changeGoal(goal.id, JSONObject().put("archived", true)) }.padding(4.dp))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(newGoal, "New goal", Modifier.weight(1f)) { newGoal = it }
            TinyAction("Add") {
                if (newGoal.isNotBlank()) editing.addGoal(newGoal.trim())
                newGoal = ""
            }
        }
    }
}

private fun summary(task: TaskDef, goals: List<GoalDef>): String {
    val goal = goals.firstOrNull { it.id == task.goalId }?.title
    val often = when (task.kind) {
        TaskDef.REPEATING -> weekdaysLabel(task.weekdays.toSet())
        TaskDef.PROGRESSING -> "ongoing"
        else -> "once"
    }
    return listOfNotNull(goal, often, BudgetText.minutes(task.defaultMinutes.toDouble())).joinToString(" · ")
}

private fun newTask(tasks: List<TaskDef>) = TaskDef(0, "", null, TaskDef.REPEATING, emptyList(), 15, 90, 50, null, null, "",
    (tasks.maxOfOrNull { it.position } ?: -1) + 1, false)

/** The fields that changed, as a PATCH body. */
private fun diff(before: TaskDef, after: TaskDef): JSONObject {
    val a = before.toJson()
    val b = after.toJson()
    val change = JSONObject()
    for (key in b.keys()) if (a.opt(key).toString() != b.opt(key).toString()) change.put(key, b.get(key))
    return change
}

@Composable
private fun Field(value: String, placeholder: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val colors = panelColors()
    Box(modifier.border(1.dp, colors.line).padding(horizontal = 8.dp, vertical = 10.dp)) {
        if (value.isEmpty()) PText(placeholder, size = 15.sp, color = colors.muted)
        BasicTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = true,
            textStyle = TextStyle(fontFamily = Mono, fontSize = 15.sp, color = colors.fg), cursorBrush = SolidColor(colors.fg))
    }
}

@Composable
private fun Chip(text: String, on: Boolean, onClick: () -> Unit) {
    val colors = panelColors()
    Box(Modifier.heightIn(min = 36.dp).background(if (on) colors.fg else colors.panel).border(1.dp, colors.fg)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        PText(text, size = 13.sp, color = if (on) colors.bg else colors.fg)
    }
}

/** − 50 min + */
@Composable
private fun Minutes(label: String, value: Int, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        PText(label, Modifier.weight(1f), size = 14.sp)
        Chip("−", false) { onChange((value - EarnPlans.STEP).coerceAtLeast(0)) }
        PText(BudgetText.minutes(value.toDouble()), Modifier.width(112.dp).padding(horizontal = 8.dp), size = 14.sp, maxLines = 1)
        Chip("+", false) { onChange(value + EarnPlans.STEP) }
    }
}

@Composable
private fun TaskEditor(task: TaskDef, goals: List<GoalDef>, onCancel: () -> Unit, onSave: (TaskDef) -> Unit, onRemove: (() -> Unit)?) {
    val colors = panelColors()
    var draft by remember(task.id) { mutableStateOf(task) }
    var advanced by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).border(1.dp, colors.line).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(draft.title, "What is the task?") { draft = draft.copy(title = it) }
        val active = goals.filter { !it.archived }
        if (active.isNotEmpty()) {
            Small("Goal")
            FlowChips(listOf<Pair<Long?, String>>(null to "None") + active.map { it.id to it.title }, draft.goalId) { draft = draft.copy(goalId = it) }
        }
        Small("How often")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { kinds.forEach { (kind, label) -> Chip(label, draft.kind == kind) { draft = draft.copy(kind = kind) } } }
        if (draft.kind == TaskDef.REPEATING) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            dayNames.forEach { (day, letter) ->
                val on = draft.weekdays.isEmpty() || day in draft.weekdays
                Chip(letter, on) {
                    val current = if (draft.weekdays.isEmpty()) (0..6).toSet() else draft.weekdays.toSet()
                    val next = if (day in current) current - day else current + day
                    draft = draft.copy(weekdays = if (next.size == 7 || next.isEmpty()) emptyList() else next.sorted())
                }
            }
        }
        Minutes("Usually", draft.defaultMinutes) { draft = draft.copy(defaultMinutes = it, maxMinutes = maxOf(draft.maxMinutes, it)) }
        Row(Modifier.tapRow(if (advanced) "Hide advanced" else "Advanced") { advanced = !advanced }) {
            Small(if (advanced) "Advanced ▾" else "Advanced ▸", Modifier.padding(top = 8.dp))
        }
        if (advanced) {
            Minutes("Bare minimum (dead day)", draft.minMinutes) { draft = draft.copy(minMinutes = minOf(it, draft.maxMinutes)) }
            Minutes("Most", draft.maxMinutes) { draft = draft.copy(maxMinutes = maxOf(it, draft.minMinutes)) }
            Minutes("Level 2 at", draft.level2Minutes ?: 0) { draft = draft.copy(level2Minutes = it.takeIf { m -> m > 0 }) }
            Minutes("Level 3 at", draft.level3Minutes ?: 0) { draft = draft.copy(level3Minutes = it.takeIf { m -> m > 0 }) }
            Small("Level 2 and 3 at 0 min follow the day's target.")
            Field(draft.notes, "Notes") { draft = draft.copy(notes = it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BigButton("Save", Modifier.weight(1f), enabled = draft.title.isNotBlank()) { onSave(draft.copy(title = draft.title.trim())) }
            BigButton("Cancel", Modifier.weight(1f), filled = false, onClick = onCancel)
        }
        if (onRemove != null) Row(Modifier.tapRow("Remove ${task.title}") { onRemove() }) { Small("Remove this task", Modifier.padding(top = 6.dp)) }
    }
}

@Composable
private fun FlowChips(options: List<Pair<Long?, String>>, selected: Long?, onSelect: (Long?) -> Unit) {
    // A few per row; goals are few.
    options.chunked(3).forEach { row ->
        Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEach { (id, label) -> Chip(label, selected == id) { onSelect(id) } }
        }
    }
}

@Suppress("unused")
private fun JSONArray.ids(): List<Long> = (0 until length()).map { optLong(it) }
