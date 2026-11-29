package cyou.rime.telemetry.collector.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cyou.rime.telemetry.collector.BudgetText
import cyou.rime.telemetry.collector.CellState
import cyou.rime.telemetry.collector.EditQueue
import cyou.rime.telemetry.collector.HabitCells
import cyou.rime.telemetry.collector.HabitRows
import cyou.rime.telemetry.collector.HabitsState
import cyou.rime.telemetry.collector.TickQueue
import cyou.rime.telemetry.collector.TodayState
import cyou.rime.telemetry.collector.TodayText
import cyou.rime.telemetry.collector.WeekCell
import kotlinx.coroutines.flow.first

/** The app's four places, as the panel's bottom bar names them. */
enum class Place(val label: String, val icon: ImageVector) {
    TODAY("Today", Icons.Filled.Home),
    HABITS("Habits", Icons.Filled.CheckCircle),
    ACTIVITY("Activity", Icons.Filled.DateRange),
    SETTINGS("Settings", Icons.Filled.Settings),
}

/**
 * The bar along the bottom. With the panel's look: the panel's segments
 * under a 2dp rule, the place in use filled (web/src/lib/PlaceNav.svelte).
 * With Material You: the navigation bar.
 */
@Composable
fun PlaceBar(current: Place, onSelect: (Place) -> Unit) {
    if (!isPanel()) {
        // Material 3 Expressive's short navigation bar.
        ShortNavigationBar {
            for (place in Place.entries) {
                ShortNavigationBarItem(selected = place == current, onClick = { onSelect(place) }, icon = { Icon(place.icon, contentDescription = null) }, label = { Text(place.label) })
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.navigationBars)) {
        HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.onSurface)
        val colors = segmentColors()
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            Place.entries.forEachIndexed { index, place ->
                SegmentedButton(
                    selected = place == current,
                    onClick = { onSelect(place) },
                    shape = segmentShape(index, Place.entries.size),
                    colors = colors.copy(activeBorderColor = Color.Transparent, inactiveBorderColor = Color.Transparent, inactiveContainerColor = MaterialTheme.colorScheme.background),
                    icon = {},
                    modifier = Modifier.height(52.dp),
                    label = { Text(place.label, style = MaterialTheme.typography.labelLarge, fontWeight = if (place == current) FontWeight.Bold else FontWeight.Normal) },
                )
            }
        }
    }
}

/** A short notice: in the screen's snackbar, or as a line where there is none. */
@Composable
fun Notice(text: String?, modifier: Modifier = Modifier) {
    text ?: return
    val notices = LocalNotices.current
    if (notices == null) Small(text, modifier) else LaunchedEffect(text) { notices.showSnackbar(text) }
}

@Composable
fun TodayScreen(
    state: TodayState,
    dateLabel: String,
    /** "Saved at 14:20 · the server can't be reached" while the server can't be reached. */
    stale: String?,
    notice: String?,
    /** Why the door could not be cancelled, when it could not. */
    doorNotice: String?,
    zone: java.time.ZoneId,
    doorBusy: Boolean,
    onTick: (Long, Boolean) -> Unit,
    onCancelDoor: (Long) -> Unit,
    /** Under a habit with a rule: "Karantina İskelesi · 420 m away", or "reached 08:12". */
    ruleLines: Map<Long, String> = emptyMap(),
    /** True until the first try to reach the server is over: what is not saved yet shows as grey shapes. */
    waiting: Boolean = false,
    /** Earned distractions, when on: tasks and the bank replace the budget, the door and the emergency unlock. */
    earn: cyou.rime.telemetry.collector.EarnState? = null,
    earnHandlers: EarnHandlers? = null,
    earnNotice: String? = null,
    eveningReview: Boolean = false,
    now: java.time.Instant = java.time.Instant.now(),
) = AppPage("Today", note = dateLabel) {
    val colors = panelColors()
    if (stale != null) {
        Small(stale)
        Gap(10.dp)
    }
    if (earn != null && earnHandlers != null) {
        Notice(earnNotice, Modifier.padding(bottom = 8.dp))
        EarnToday(earn, now, earnHandlers, eveningReview, waiting)
    }

    // Habits first: they are the point of the day (owner 2026-11-26).
    val habits = state.habits
    PanelCard("Habits", if (!habits.isNullOrEmpty()) "${habits.count { it.done }} of ${habits.size}" else "") {
        when {
            habits == null && waiting -> repeat(3) {
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SquareCheck(false, false)
                    PlaceholderBar(listOf(0.6f, 0.45f, 0.7f)[it])
                }
            }
            habits == null -> Small("Unknown: today's habits were never saved on this phone.", Modifier.padding(top = 6.dp))
            habits.isEmpty() -> Small("No habits scheduled today.", Modifier.padding(top = 6.dp))
            else -> habits.forEachIndexed { index, habit ->
                val last = index == habits.lastIndex
                Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = if (last) 2.dp else 10.dp)) {
                    Row(
                        Modifier.tapRow("${habit.name}, ${if (habit.done) "done" else "not done"}", enabled = state.ticksOpen, role = androidx.compose.ui.semantics.Role.Checkbox) { onTick(habit.id, !habit.done) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SquareCheck(habit.done, state.ticksOpen)
                        PText(habit.name, Modifier.weight(1f), color = if (habit.done) colors.muted else colors.fg, size = 15.sp)
                        val worth = HabitCells.worth(habit.value)
                        if (worth.isNotEmpty() && state.budget?.enabled != false && earn == null) Small(worth)
                    }
                    ruleLines[habit.id]?.let { Small(it, Modifier.padding(start = 40.dp, bottom = 4.dp)) }
                    WeekStrip(state.strips[habit.id].orEmpty(), letters = last, modifier = Modifier.padding(start = 40.dp))
                }
                if (!last) RowRule()
            }
        }
        if (!state.ticksOpen && !habits.isNullOrEmpty()) Small("Bedtime has started, so today's habits are closed.", Modifier.padding(top = 6.dp))
        Notice(notice, Modifier.padding(top = 6.dp))
    }

    // The distraction time, kept small. There is no way to open early here:
    // the block screen asks when a distraction is opened.
    val budget = state.budget
    if (earn == null) PanelCard("Distraction time", state.bedtimeLabel) {
        when {
            budget == null && !state.budgetUnknown && waiting -> {
                PlaceholderLines(2)
                Gap(8.dp)
                ThinBar(0f, "")
            }
            budget == null && state.budgetUnknown -> Small("Unknown while the server can't be reached.", Modifier.padding(top = 6.dp))
            budget == null -> Small("Unknown: the budget was never saved on this phone.", Modifier.padding(top = 6.dp))
            !budget.enabled -> Small("The budget is off. Distractions follow the other rules.", Modifier.padding(top = 6.dp))
            else -> {
                Text(BudgetText.minutes(budget.left), Modifier.padding(top = 6.dp, bottom = 8.dp), style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp))
                Small("left of ${BudgetText.minutes(budget.budget)} · ${TodayText.budgetLine(budget, zone)}", Modifier.padding(bottom = 8.dp))
                ThinBar(TodayText.leftShare(budget), "Distraction time left")
                val door = state.door
                val doorId = state.doorId
                if (door != null) {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Tag("door ${door.first}")
                        PText(" ${door.second}", Modifier.weight(1f), size = 12.5.sp)
                        if (door.first == "waiting" && doorId != null) TextButton(onClick = { onCancelDoor(doorId) }, enabled = !doorBusy, shape = buttonShape()) { Text("Cancel") }
                    }
                }
                Notice(doorNotice, Modifier.padding(top = 4.dp))
            }
        }
    }

    PanelCard("Right now", state.rightNow?.since?.takeIf { it.isNotEmpty() && !state.budgetUnknown }?.let { "since $it" }.orEmpty()) {
        val now = state.rightNow
        when {
            state.budgetUnknown -> Small("Unknown while the server can't be reached.", Modifier.padding(top = 6.dp))
            now == null && waiting -> PlaceholderLines(1)
            now == null -> Small("Unknown: nothing was read from the Mac.", Modifier.padding(top = 6.dp))
            else -> {
                PText(now.line, Modifier.padding(vertical = 6.dp), size = 16.5.sp)
                now.note?.let { note ->
                    Row(Modifier.padding(vertical = 4.dp).height(IntrinsicSize.Min)) {
                        VerticalDivider(Modifier.fillMaxHeight(), thickness = 3.dp, color = MaterialTheme.colorScheme.onSurface)
                        Small(note, Modifier.padding(start = 8.dp), color = colors.fg)
                    }
                }
            }
        }
    }
}

/** One habit's last seven days across the row, today outlined; the weekday letters under the last. */
@Composable
fun WeekStrip(cells: List<WeekCell>, letters: Boolean, modifier: Modifier = Modifier) {
    if (cells.isEmpty()) return
    val colors = panelColors()
    Column(modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(22.dp).semantics { contentDescription = "Last 7 days" }) {
            val gap = 4.dp.toPx()
            val inset = 2.dp.toPx()
            val width = (size.width - gap * (cells.size - 1) - inset * 2) / cells.size
            val height = 18.dp.toPx()
            cells.forEachIndexed { index, cell ->
                val topLeft = Offset(inset + index * (width + gap), inset)
                habitCell(cell.state, colors, topLeft, Size(width, height))
                if (cell.today) {
                    val px = 1.dp.toPx()
                    drawRect(colors.fg, topLeft - Offset(1.5f * px, 1.5f * px), Size(width + 3 * px, height + 3 * px), style = Stroke(px))
                }
            }
        }
        if (letters) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (cell in cells) {
                    Text(cell.letter.toString(), Modifier.weight(1f), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp, letterSpacing = androidx.compose.ui.unit.TextUnit.Unspecified),
                        color = if (cell.today) colors.fg else colors.muted, fontWeight = if (cell.today) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

/** What the Habits screen changes, each saved on the phone at once and sent when the server can be reached. */
class HabitEditing(
    val rename: (Long, String) -> Unit,
    val weekdays: (Long, List<Int>) -> Unit,
    val archive: (Long, Boolean) -> Unit,
    val add: (String) -> Unit,
    val reasons: (List<String>) -> Unit,
    /** Opens the place picker for a habit's rule. */
    val pickRule: (Long) -> Unit = {},
    /** Removes a habit's rule. */
    val clearRule: (Long) -> Unit = {},
    /** Sets right a settled day: the habit was done that day, or not. */
    val fixDay: (Long, String, Boolean) -> Unit = { _, _, _ -> },
)

@Composable
fun HabitsScreen(
    state: HabitsState,
    stale: String?,
    notice: String?,
    editing: HabitEditing,
    /** Edit mode on the habits' rows, kept while a rule's place is picked. */
    editMode: Boolean = false,
    onEditMode: (Boolean) -> Unit = {},
    /** True until the first try to reach the server is over. */
    waiting: Boolean = false,
    /** Under a habit with a rule: "Karantina İskelesi · 420 m away". */
    ruleLines: Map<Long, String> = emptyMap(),
) = AppPage("Habits") {
    if (stale != null) {
        Small(stale)
        Gap(10.dp)
    }
    // The year first, each habit once on its own row; Edit makes those rows
    // the editor (owner 2026-11-27). The reasons come after.
    HabitsCard(state, notice, editing, editMode, onEditMode, waiting, ruleLines)
    ReasonsCard(state.reasons, editing.reasons, waiting && state.habits == null)
}

/** Monday first, as the panel lists them; 0 is Sunday. */
private val weekdayNames = listOf(1 to "Mon", 2 to "Tue", 3 to "Wed", 4 to "Thu", 5 to "Fri", 6 to "Sat", 0 to "Sun")

/** "every day", or the days in order: "Mon Wed Fri". */
fun weekdaysLabel(days: Set<Int>): String =
    if (days.isEmpty() || days.containsAll(listOf(0, 1, 2, 3, 4, 5, 6))) "every day" else weekdayNames.filter { it.first in days }.joinToString(" ") { it.second }

/**
 * All habits' year, then each habit once: its name, runs and rule line over
 * its year. In edit mode the same rows rename in place, open their days and
 * rule, and can be removed; a last row adds one.
 */
@Composable
private fun HabitsCard(
    state: HabitsState,
    notice: String?,
    editing: HabitEditing,
    editMode: Boolean,
    onEditMode: (Boolean) -> Unit,
    waiting: Boolean,
    ruleLines: Map<Long, String>,
) {
    val colors = panelColors()
    val notices = LocalNotices.current
    var naming by remember { mutableStateOf<Long?>(null) }
    var days by remember { mutableStateOf<Long?>(null) }
    var rules by remember { mutableStateOf<Long?>(null) }
    var adding by remember { mutableStateOf(false) }
    var removed by remember { mutableStateOf<Long?>(null) }
    // A settled day picked on a habit's row in edit mode, to be set right.
    var fixing by remember { mutableStateOf<Pair<Long, String>?>(null) }
    // Removed: said once with Undo, in the snackbar when there is one, else under the rows for five seconds.
    LaunchedEffect(removed) {
        val gone = removed ?: return@LaunchedEffect
        if (notices != null) {
            val result = notices.showSnackbar("Removed", actionLabel = "Undo", duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) editing.archive(gone, false)
        } else kotlinx.coroutines.delay(5_000)
        removed = null
    }
    val heatmap = state.heatmap
    val known = state.habits != null || heatmap != null
    val rows = remember(state.habits, heatmap) { HabitRows.merge(state.habits, heatmap) }
    PanelCard("Habits", action = if (!known) null else ({
        TinyAction(if (editMode) "Done" else "Edit") {
            naming = null
            days = null
            rules = null
            adding = false
            fixing = null
            onEditMode(!editMode)
        }
    })) {
        if (!known) {
            if (waiting) YearPlaceholder() else Small("Unknown: the habits were never saved on this phone.", Modifier.padding(top = 6.dp))
            return@PanelCard
        }
        val layout = HabitCells.layout(state.openDay, 371)
        // One scroll for every row, so the weeks line up; it opens on the newest days.
        val scroll = rememberScrollState()
        LaunchedEffect(layout.weeks.size) {
            val end = snapshotFlow { scroll.maxValue }.first { it in 1 until Int.MAX_VALUE }
            scroll.scrollTo(end)
        }
        Gap(8.dp)
        when {
            heatmap != null -> {
                RowHead("All habits", "Share of the day's habits done", archived = false)
                MonthRow(layout, scroll)
                Grid(layout.weeks, scroll) { day ->
                    when (val level = HabitCells.level(heatmap.combined[day])) {
                        -1 -> CellState.UNKNOWN to null
                        0 -> CellState.MISSED to null
                        4 -> CellState.DONE to null
                        else -> CellState.DONE to lerp(colors.panel, colors.done, listOf(0f, .35f, .6f, .8f)[level])
                    }
                }
            }
            waiting -> YearPlaceholder()
            else -> Small("Unknown: the year was never saved on this phone.", Modifier.padding(top = 10.dp))
        }
        if (rows.isEmpty() && !adding && removed == null) Small("No habits yet. Once you add one, its days show here.", Modifier.padding(top = 10.dp))
        for (row in rows) {
            key(row.id) {
                val habit = row.def
                Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                    if (editMode && habit != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (naming == habit.id) {
                                EditField(habit.name, "Name of ${habit.name}", 100, Modifier.weight(1f), onCancel = { naming = null }) { text ->
                                    naming = null
                                    val name = text.trim()
                                    if (removed != habit.id && name.isNotEmpty() && name != habit.name) editing.rename(habit.id, name)
                                }
                            } else {
                                PText(habit.name, Modifier.weight(1f), size = 15.sp, weight = FontWeight.Bold)
                                IconButton(onClick = { naming = habit.id; adding = false }) { Icon(Icons.Filled.Edit, contentDescription = "Rename ${habit.name}") }
                            }
                            TextButton(onClick = {
                                removed = habit.id
                                naming = null
                                days = null
                                rules = null
                                editing.archive(habit.id, true)
                            }, shape = buttonShape()) { Text("Remove") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AssistChip(onClick = { days = if (days == habit.id) null else habit.id }, label = { Text(weekdaysLabel(habit.weekdays)) })
                            // The rule: a place to go to, which ticks the habit by itself.
                            AssistChip(onClick = { rules = if (rules == habit.id) null else habit.id },
                                label = { Text("Rule: ${cyou.rime.telemetry.collector.RuleText.summary(habit.rule)}", maxLines = 1) })
                        }
                        if (days == habit.id) DayToggles(habit.weekdays) { editing.weekdays(habit.id, it) }
                        if (rules == habit.id) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                TextButton(onClick = { rules = null; editing.pickRule(habit.id) }, shape = buttonShape()) { Text("Go to a place") }
                                if (habit.rule != null) TextButton(onClick = { rules = null; editing.clearRule(habit.id) }, shape = buttonShape()) { Text("No rule") }
                            }
                        }
                        Gap(4.dp)
                    } else {
                        RowHead(row.name, HabitCells.runs(row.year?.currentRun ?: 0, row.year?.longestRun ?: 0), row.archived)
                        ruleLines[row.id]?.let { Small(it, Modifier.padding(bottom = 3.dp)) }
                    }
                    val queued = TickQueue.doneByDay(state.queued, row.id)
                    val settled = { day: String -> day < state.openDay || day == state.openDay && state.openDayClosed }
                    val cellOf = { day: String ->
                        when {
                            queued[day] == true -> CellState.DONE
                            queued[day] == false && settled(day) -> CellState.MISSED
                            // Once bedtime has started, a today not done is missed until set right.
                            else -> HabitCells.year(row.year?.days?.get(day), day, state.openDay)
                                .let { if (it == CellState.OPEN && day == state.openDay && state.openDayClosed) CellState.MISSED else it }
                        }
                    }
                    // In edit mode a settled day can be set right: tap it, then say which (owner 2026-11-28).
                    val onTap: ((String) -> Unit)? = if (!editMode) null else { day ->
                        val cell = cellOf(day)
                        fixing = if (settled(day) && (cell == CellState.DONE || cell == CellState.MISSED)) row.id to day else null
                    }
                    Grid(layout.weeks, scroll, onTap) { day -> cellOf(day) to null }
                    val picked = fixing?.takeIf { editMode && it.first == row.id }?.second
                    if (picked != null) {
                        val done = cellOf(picked) == CellState.DONE
                        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Small("${HabitCells.dayLabel(picked)}: ${if (done) "done" else "missed"}")
                            TextButton(onClick = {
                                fixing = null
                                editing.fixDay(row.id, picked, !done)
                            }, shape = buttonShape()) { Text(if (done) "Mark missed" else "Mark done") }
                        }
                    }
                }
            }
        }
        val gone = removed
        if (gone != null && notices == null) {
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Small("Removed")
                TextButton(onClick = {
                    removed = null
                    editing.archive(gone, false)
                }, shape = buttonShape()) { Text("Undo") }
            }
        }
        if (editMode) {
            if (adding) {
                EditField("", "New habit", 100, Modifier.fillMaxWidth().padding(top = 6.dp), onCancel = { adding = false }) { text ->
                    adding = false
                    if (text.isNotBlank()) editing.add(text.trim())
                }
            } else AddButton("Add a habit") { adding = true; naming = null }
        }
        Notice(notice, Modifier.padding(top = 6.dp))
    }
}

/** "+ Add …" under a list. */
@Composable
fun AddButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier.padding(top = 6.dp), shape = buttonShape()) {
        Icon(Icons.Filled.Add, contentDescription = null, Modifier.size(18.dp))
        Text(text, Modifier.padding(start = 6.dp))
    }
}

/** A row's name and note: runs for a habit, what the shades mean for All habits. */
@Composable
private fun RowHead(name: String, note: String, archived: Boolean) {
    // The whole name on its line, the runs under it (owner 2026-11-27: names were cut short).
    Column(Modifier.fillMaxWidth().padding(bottom = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PText(name, Modifier.weight(1f, fill = false), size = 13.5.sp, weight = FontWeight.Bold)
            if (archived) Tag("archived")
        }
        Small(note)
    }
}

/** Grey shapes where the year's rows go, while nothing is saved yet. */
@Composable
private fun YearPlaceholder() {
    repeat(2) {
        Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            PlaceholderBar(0.45f)
            Gap(6.dp)
            Box(Modifier.fillMaxWidth().height((CELL + CELL_GAP) * 7).background(panelColors().soft))
        }
    }
}

/** The seven days as segments; every day shows all seven on. The last day on stays on. */
@Composable
private fun DayToggles(current: Set<Int>, onChange: (List<Int>) -> Unit) {
    val on = if (current.isEmpty()) setOf(0, 1, 2, 3, 4, 5, 6) else current
    MultiSegments(weekdayNames.map { it.first }, on, { day -> weekdayNames.first { it.first == day }.second }, modifier = Modifier.padding(vertical = 6.dp)) {
        onChange(EditQueue.normalize(it))
    }
}

/** The reasons as text; Edit makes each edit in place (emptying one removes it) and a last row adds one. */
@Composable
private fun ReasonsCard(reasons: List<String>, onSave: (List<String>) -> Unit, waiting: Boolean) {
    var editMode by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var adding by remember { mutableStateOf(false) }
    PanelCard("Reasons", action = if (waiting) null else ({
        TinyAction(if (editMode) "Done" else "Edit") {
            editing = null
            adding = false
            editMode = !editMode
        }
    })) {
        if (waiting) {
            PlaceholderLines(2)
            return@PanelCard
        }
        if (reasons.isEmpty() && !adding) Small("No reasons yet.", Modifier.padding(top = 6.dp))
        reasons.forEachIndexed { index, reason ->
            when {
                editMode && editing == index -> EditField(reason, "Reason", 500, Modifier.fillMaxWidth().padding(top = 6.dp), onCancel = { editing = null }) { text ->
                    editing = null
                    val line = text.trim()
                    if (line != reason) onSave(if (line.isEmpty()) reasons.filterIndexed { i, _ -> i != index } else reasons.mapIndexed { i, old -> if (i == index) line else old })
                }
                editMode -> Row(verticalAlignment = Alignment.CenterVertically) {
                    PText(reason, Modifier.weight(1f).padding(top = 8.dp, bottom = 4.dp), size = 15.sp)
                    IconButton(onClick = { editing = index; adding = false }) { Icon(Icons.Filled.Edit, contentDescription = "Change this reason") }
                }
                else -> PText(reason, Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), size = 15.sp)
            }
        }
        if (editMode) {
            if (adding) {
                EditField("", "New reason", 500, Modifier.fillMaxWidth().padding(top = 6.dp), onCancel = { adding = false }) { text ->
                    adding = false
                    if (text.isNotBlank()) onSave(reasons + text.trim())
                }
            } else AddButton("Add a reason") { adding = true; editing = null }
        }
    }
}

/**
 * Text edited in place, focused at once. Enter or leaving the field (another
 * place, another row) saves; Escape or back cancels.
 */
@Composable
fun EditField(initial: String, label: String, maxLength: Int, modifier: Modifier = Modifier, onCancel: () -> Unit, onDone: (String) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    val closed = remember { booleanArrayOf(false) }
    var focused by remember { mutableStateOf(false) }
    val done by rememberUpdatedState(onDone)
    val cancel by rememberUpdatedState(onCancel)
    val text by rememberUpdatedState(value.text)
    fun finish(save: Boolean) {
        if (closed[0]) return
        closed[0] = true
        if (save) done(text) else cancel()
    }
    BackHandler { finish(false) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    DisposableEffect(Unit) { onDispose { finish(true) } }
    val fieldModifier = modifier.focusRequester(focus)
        .onFocusChanged { if (it.isFocused) focused = true else if (focused) finish(true) }
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (event.key) {
                Key.Escape -> { finish(false); true }
                Key.Enter, Key.NumPadEnter -> { finish(true); true }
                else -> false
            }
        }
        .semantics { contentDescription = label }
    val options = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done)
    val actions = KeyboardActions(onDone = { finish(true) })
    val onChange = { next: TextFieldValue -> if (next.text.length <= maxLength) value = next }
    if (isPanel()) {
        val scheme = MaterialTheme.colorScheme
        TextField(value, onChange, fieldModifier, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
            keyboardOptions = options, keyboardActions = actions,
            colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = scheme.onSurface, unfocusedIndicatorColor = scheme.onSurface, cursorColor = scheme.onSurface))
    } else OutlinedTextField(value, onChange, fieldModifier, singleLine = true, keyboardOptions = options, keyboardActions = actions)
}

private val CELL = 11.dp
private val CELL_GAP = 2.dp
private val LABELS = 26.dp
private val weekdayLabels = listOf("Mon", "", "Wed", "", "Fri", "", "")

/** The month names over the weeks, scrolled with the rows. */
@Composable
private fun MonthRow(layout: HabitCells.Layout, scroll: ScrollState) {
    val colors = panelColors()
    Row(Modifier.fillMaxWidth()) {
        Box(Modifier.width(LABELS))
        Box(Modifier.weight(1f).horizontalScroll(scroll)) {
            Box(Modifier.width((CELL + CELL_GAP) * layout.weeks.size).height(14.dp)) {
                for ((label, column) in layout.months) {
                    Small(label, Modifier.offset(x = (CELL + CELL_GAP) * column), color = colors.muted)
                }
            }
        }
    }
}

/** Seven rows of days, weeks as columns, with the weekday names kept at the left. */
@Composable
private fun Grid(weeks: List<List<String?>>, scroll: ScrollState, onTap: ((String) -> Unit)? = null, cell: (String) -> Pair<CellState, androidx.compose.ui.graphics.Color?>) {
    val colors = panelColors()
    val height = (CELL + CELL_GAP) * 7
    Row(Modifier.fillMaxWidth()) {
        Column(Modifier.width(LABELS)) {
            for (label in weekdayLabels) {
                Box(Modifier.size(LABELS - 2.dp, CELL + CELL_GAP), contentAlignment = Alignment.CenterStart) {
                    Text(label, style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.sp, lineHeight = 9.sp), color = colors.muted)
                }
            }
        }
        Box(Modifier.weight(1f).horizontalScroll(scroll)) {
            val tap = rememberUpdatedState(onTap)
            val taps = if (onTap == null) Modifier else Modifier.pointerInput(weeks) {
                detectTapGestures { offset ->
                    val step = (CELL + CELL_GAP).toPx()
                    weeks.getOrNull((offset.x / step).toInt())?.getOrNull((offset.y / step).toInt())?.let { tap.value?.invoke(it) }
                }
            }
            Canvas(Modifier.width((CELL + CELL_GAP) * weeks.size).height(height).then(taps)) {
                val step = (CELL + CELL_GAP).toPx()
                val side = CELL.toPx()
                weeks.forEachIndexed { column, week ->
                    week.forEachIndexed { row, day ->
                        if (day != null) {
                            val (state, fill) = cell(day)
                            habitCell(state, colors, Offset(column * step, row * step), Size(side, side), fill)
                        }
                    }
                }
            }
        }
    }
}
