package cyou.rime.telemetry.collector.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import org.json.JSONObject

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
) = AppPage(title, note = dayLabel, onBack = onClose) {
    val colors = panelColors()
    var plan by remember(initial) { mutableStateOf(initial) }
    val byId = tasks.associateBy { it.id }
    if (review != null) ReviewCard(review, reviewLabel)
    PanelCard(if (review != null) "Tomorrow" else "Today's plan", action = { TinyAction("Tasks", onEditTasks) }) {
        if (initial.suggested && !initial.confirmed) Small("Suggested from your tasks. Change anything, then save.", Modifier.padding(top = 4.dp))
        SwitchRow("Dead day (rest and recover)", plan.dead) { plan = EarnPlans.withDead(plan, tasks, it) }
        plan.items.forEach { item ->
            val task = byId[item.taskId] ?: return@forEach
            val range = EarnPlans.range(task, plan.dead)
            Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PText(task.title, Modifier.weight(1f), size = 15.sp, weight = FontWeight.Bold)
                    PText(BudgetText.minutes(item.minutes.toDouble()), size = 15.sp)
                    IconButton(onClick = { plan = plan.copy(items = plan.items.filter { it.taskId != task.id }) }) {
                        Icon(Icons.Filled.Close, contentDescription = "Take ${task.title} out of the plan")
                    }
                }
                if (range.last > range.first) Slider(
                    value = item.minutes.toFloat().coerceIn(range.first.toFloat(), range.last.toFloat()),
                    onValueChange = { value ->
                        val minutes = EarnPlans.snap(value, range)
                        plan = plan.copy(items = plan.items.map { if (it.taskId == task.id) it.copy(minutes = minutes) else it })
                    },
                    valueRange = range.first.toFloat()..range.last.toFloat(),
                )
            }
        }
        val missing = tasks.filter { task -> !task.archived && plan.items.none { it.taskId == task.id } }
        if (missing.isNotEmpty()) {
            Small("Add", Modifier.padding(top = 12.dp))
            missing.forEach { task ->
                AddButton(task.title) {
                    val minutes = EarnPlans.clamp(task.defaultMinutes.takeIf { it > 0 } ?: task.maxMinutes, task, plan.dead).let { if (plan.dead) task.minMinutes else it }
                    plan = plan.copy(items = plan.items + PlanItem(task.id, minutes))
                }
            }
        }
        if (tasks.isEmpty()) Small("No tasks yet. Add them under Tasks.", Modifier.padding(top = 8.dp), color = colors.muted)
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
            Row(Modifier.padding(top = 10.dp).height(IntrinsicSize.Min)) {
                VerticalDivider(Modifier.fillMaxHeight(), thickness = 3.dp, color = MaterialTheme.colorScheme.onSurface)
                PText(insight, Modifier.padding(start = 8.dp), size = 13.5.sp)
            }
        }
        if (state == null && facts.isEmpty()) PlaceholderLines(3)
    }
}

/** What the tasks screen changes, each saved on the phone at once and sent when it can be. */
class TaskEditing(
    val addGoal: (String) -> Unit,
    val changeGoal: (Long, JSONObject) -> Unit,
    val addTask: (TaskDef) -> Unit,
    val changeTask: (Long, JSONObject) -> Unit,
)

/**
 * Goals and tasks, simple by default: a name, how often, its goal and the
 * usual minutes. The rest of the numbers are under Advanced.
 */
@Composable
fun TasksScreen(goals: List<GoalDef>, tasks: List<TaskDef>, notice: String?, editing: TaskEditing, onClose: () -> Unit) = AppPage("Tasks", onBack = onClose) {
    Notice(notice, Modifier.padding(bottom = 8.dp))
    PanelCard("Tasks") {
        TaskList(tasks, goals, onAdd = editing.addTask, onChange = editing.changeTask)
    }
    PanelCard("Goals") {
        GoalList(goals, onAdd = editing.addGoal, onServes = { id, serves -> editing.changeGoal(id, JSONObject().put("serves", org.json.JSONArray(serves))) },
            onRemove = { id -> editing.changeGoal(id, JSONObject().put("archived", true)) })
    }
}

/** The tasks, each opening its editor in place; a last row adds one. */
@Composable
fun TaskList(tasks: List<TaskDef>, goals: List<GoalDef>, onAdd: (TaskDef) -> Unit, onChange: (Long, JSONObject) -> Unit) {
    var open by remember { mutableStateOf<Long?>(null) }
    var adding by remember { mutableStateOf(false) }
    val shown = tasks.filter { !it.archived }.sortedWith(compareBy({ it.position }, { it.id }))
    shown.forEachIndexed { index, task ->
        if (open == task.id) {
            TaskEditor(task, goals, onCancel = { open = null }, onSave = { changed ->
                open = null
                val change = diff(task, changed)
                if (change.length() > 0) onChange(task.id, change)
            }, onRemove = {
                open = null
                onChange(task.id, JSONObject().put("archived", true))
            })
        } else {
            Column(Modifier.tapRow("Edit ${task.title}") { open = task.id; adding = false }.padding(vertical = 8.dp)) {
                PText(task.title, size = 15.sp, weight = FontWeight.Bold)
                Small(summary(task, goals))
            }
        }
        if (index < shown.lastIndex) RowRule()
    }
    if (adding) {
        TaskEditor(newTask(tasks), goals, onCancel = { adding = false }, onSave = {
            adding = false
            if (it.title.isNotBlank()) onAdd(it)
        }, onRemove = null)
    } else AddButton("Add task") { adding = true; open = null }
}

/** The goals, what each serves, and a field to add one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GoalList(goals: List<GoalDef>, onAdd: (String) -> Unit, onServes: (Long, List<Long>) -> Unit, onRemove: (Long) -> Unit, empty: String = "") {
    var newGoal by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<Long?>(null) }
    val active = goals.filter { !it.archived }
    if (active.isEmpty() && empty.isNotEmpty()) Small(empty, Modifier.padding(vertical = 10.dp))
    active.forEachIndexed { index, goal ->
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                PText(goal.title, size = 15.sp)
                val serves = goal.serves.mapNotNull { id -> active.firstOrNull { it.id == id }?.title }
                if (serves.isNotEmpty()) Small("serves " + serves.joinToString(", "))
            }
            // What it serves: the other goals, picked by tapping.
            if (active.size > 1) TextButton(onClick = { open = if (open == goal.id) null else goal.id }, shape = buttonShape()) { Text("Serves") }
            IconButton(onClick = { onRemove(goal.id) }) { Icon(Icons.Filled.Close, contentDescription = "Remove ${goal.title}") }
        }
        AnimatedVisibility(open == goal.id) {
            FlowRow(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                active.filter { it.id != goal.id }.forEach { other ->
                    val on = other.id in goal.serves
                    Chip(other.title, on) { onServes(goal.id, if (on) goal.serves - other.id else goal.serves + other.id) }
                }
            }
        }
        if (index < active.lastIndex) RowRule()
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LineField(newGoal, "Add a goal…", Modifier.weight(1f), onDone = {
            if (newGoal.isNotBlank()) onAdd(newGoal.trim())
            newGoal = ""
        }) { newGoal = it.take(100) }
        TextButton(onClick = {
            if (newGoal.isNotBlank()) onAdd(newGoal.trim())
            newGoal = ""
        }, enabled = newGoal.isNotBlank(), shape = buttonShape()) { Text("Add") }
    }
    if (active.size == 1) Small("Pick goals this one helps, after you add a few.", Modifier.padding(top = 4.dp))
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

/** How often a task comes, as the editor offers it. */
private enum class Often(val label: String) { EVERY_DAY("Every day"), SOME_DAYS("Some days"), ONCE("Once") }

private val dayNames = listOf(1 to "M", 2 to "T", 3 to "W", 4 to "T", 5 to "F", 6 to "S", 0 to "S")

/** A label, the value on the right, and a slider in steps of five minutes. */
@Composable
private fun MinutesSlider(label: String, value: Int, range: IntRange, zeroLabel: String? = null, onChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PText(label, Modifier.weight(1f), size = 14.sp)
            PText(if (value == 0 && zeroLabel != null) zeroLabel else BudgetText.minutes(value.toDouble()), size = 14.sp)
        }
        Slider(
            value = value.toFloat().coerceIn(range.first.toFloat(), range.last.toFloat()),
            onValueChange = { onChange((Math.round(it / EarnPlans.STEP) * EarnPlans.STEP).coerceIn(range.first, range.last)) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
}

/**
 * One task: its name, how often (every day, some days, once), its goal and
 * the usual minutes. The minimum, the maximum, the levels and whether it
 * has no end are under Advanced.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskEditor(task: TaskDef, goals: List<GoalDef>, onCancel: () -> Unit, onSave: (TaskDef) -> Unit, onRemove: (() -> Unit)?) {
    var draft by remember(task.id) { mutableStateOf(task) }
    var advanced by remember { mutableStateOf(false) }
    val often = when {
        draft.kind == TaskDef.ONE_OFF -> Often.ONCE
        draft.kind == TaskDef.REPEATING && draft.weekdays.isNotEmpty() -> Often.SOME_DAYS
        else -> Often.EVERY_DAY
    }
    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 8.dp), shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LineField(draft.title, "What is the task?", Modifier.fillMaxWidth()) { draft = draft.copy(title = it.take(100)) }
            Segments(Often.entries, often, { it.label }, small = true) { next ->
                draft = when (next) {
                    Often.EVERY_DAY -> draft.copy(kind = if (draft.kind == TaskDef.PROGRESSING) TaskDef.PROGRESSING else TaskDef.REPEATING, weekdays = emptyList())
                    Often.SOME_DAYS -> draft.copy(kind = TaskDef.REPEATING, weekdays = draft.weekdays.ifEmpty { listOf(1, 2, 3, 4, 5) })
                    Often.ONCE -> draft.copy(kind = TaskDef.ONE_OFF, weekdays = emptyList())
                }
            }
            if (often == Often.SOME_DAYS) {
                MultiSegments(dayNames.map { it.first }, draft.weekdays.toSet(), { day -> dayNames.first { it.first == day }.second }) { next ->
                    draft = draft.copy(weekdays = if (next.size == 7) emptyList() else next.sorted())
                }
            }
            val active = goals.filter { !it.archived }
            if (active.isNotEmpty()) {
                Small("Goal")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("None", draft.goalId == null) { draft = draft.copy(goalId = null) }
                    active.forEach { goal -> Chip(goal.title, draft.goalId == goal.id) { draft = draft.copy(goalId = goal.id) } }
                }
            }
            MinutesSlider("Usually", draft.defaultMinutes, EarnPlans.STEP..240) { draft = draft.copy(defaultMinutes = it, maxMinutes = maxOf(draft.maxMinutes, it)) }
            TextButton(onClick = { advanced = !advanced }, shape = buttonShape()) {
                Text("Advanced: minimum, maximum, levels")
                Icon(if (advanced) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null)
            }
            AnimatedVisibility(advanced) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (often == Often.EVERY_DAY) SwitchRow("No end: minutes add up over time", draft.kind == TaskDef.PROGRESSING) {
                        draft = draft.copy(kind = if (it) TaskDef.PROGRESSING else TaskDef.REPEATING)
                    }
                    MinutesSlider("Bare minimum (dead day)", draft.minMinutes, 0..draft.maxMinutes.coerceAtLeast(EarnPlans.STEP)) { draft = draft.copy(minMinutes = minOf(it, draft.maxMinutes)) }
                    MinutesSlider("Most", draft.maxMinutes, EarnPlans.STEP..480) { draft = draft.copy(maxMinutes = maxOf(it, draft.minMinutes), defaultMinutes = minOf(draft.defaultMinutes, maxOf(it, draft.minMinutes))) }
                    MinutesSlider("Level 2 at", draft.level2Minutes ?: 0, 0..draft.maxMinutes.coerceAtLeast(EarnPlans.STEP), zeroLabel = "follows the day") { draft = draft.copy(level2Minutes = it.takeIf { m -> m > 0 }) }
                    MinutesSlider("Level 3 at", draft.level3Minutes ?: 0, 0..draft.maxMinutes.coerceAtLeast(EarnPlans.STEP), zeroLabel = "follows the day") { draft = draft.copy(level3Minutes = it.takeIf { m -> m > 0 }) }
                    LineField(draft.notes, "Notes", Modifier.fillMaxWidth()) { draft = draft.copy(notes = it.take(500)) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                BigButton("Cancel", Modifier.weight(1f), filled = false, onClick = onCancel)
                BigButton("Save", Modifier.weight(1f), enabled = draft.title.isNotBlank()) { onSave(draft.copy(title = draft.title.trim())) }
            }
            if (onRemove != null) TextButton(onClick = onRemove, shape = buttonShape()) { Text("Remove this task") }
        }
    }
}
