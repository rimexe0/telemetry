package cyou.rime.telemetry.collector.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cyou.rime.telemetry.collector.EarnDraft
import cyou.rime.telemetry.collector.EarnItemRef
import cyou.rime.telemetry.collector.EarnRuleDef
import cyou.rime.telemetry.collector.HabitDef
import cyou.rime.telemetry.collector.PermissionGroup
import cyou.rime.telemetry.collector.PermissionRow
import cyou.rime.telemetry.collector.SetupData
import cyou.rime.telemetry.collector.SetupPermissions
import cyou.rime.telemetry.collector.SetupScreen
import cyou.rime.telemetry.collector.SetupSummary
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// The welcome and the setup (owner 2026-11-29, build/design/setup-mockups.html).
// Nothing is made or switched on here without a tap: goals, tasks and
// habits start as they are, and every suggestion starts off.

/** The welcome's three pages, swiped or stepped through with Next. */
@Composable
fun WelcomePager(lastLabel: String, onDone: () -> Unit, onClose: (() -> Unit)?) {
    val pager = rememberPagerState { 3 }
    val scope = rememberCoroutineScope()
    androidx.activity.compose.BackHandler(enabled = pager.currentPage > 0) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Small("${pager.currentPage + 1} of 3", Modifier.weight(1f))
            if (onClose != null) IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Close") }
        }
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
                when (page) {
                    0 -> WelcomeWhy()
                    1 -> WelcomeWhat()
                    else -> WelcomeDay()
                }
            }
        }
        Dots(pager.currentPage, 3)
        BigButton(if (pager.currentPage == 2) lastLabel else "Next", Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            if (pager.currentPage == 2) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
        }
    }
}

/** Which page of [count] shows: square dots with the panel's look, round with Material You. */
@Composable
private fun Dots(current: Int, count: Int) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.Center) {
        repeat(count) { index ->
            val on = index == current
            Box(Modifier.padding(horizontal = 3.dp).size(if (on && !isPanel()) 18.dp else 7.dp, 7.dp)
                .background(if (on) scheme.onSurface else Color.Transparent, MaterialTheme.shapes.extraSmall.takeIf { isPanel() } ?: androidx.compose.foundation.shape.CircleShape)
                .border(1.dp, if (on) scheme.onSurface else scheme.onSurfaceVariant, MaterialTheme.shapes.extraSmall.takeIf { isPanel() } ?: androidx.compose.foundation.shape.CircleShape))
        }
    }
}

@Composable
private fun WelcomeTitle(text: String) {
    Text(text, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
    if (isPanel()) HorizontalDivider(Modifier.padding(top = 8.dp, bottom = 12.dp), thickness = 2.dp, color = MaterialTheme.colorScheme.onSurface) else Gap(16.dp)
}

/** Page 1: what it is for, under a ring of light that draws itself slowly. */
@Composable
private fun WelcomeWhy() {
    SlowRing(Modifier.fillMaxWidth().height(240.dp))
    Gap(12.dp)
    Text("Start the work\nyou meant to do.", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
    Gap(12.dp)
    PText("Telemetry helps you start your tasks, stay with them, and come back when you drift. Distractions are earned by the work, never free by default.",
        color = MaterialTheme.colorScheme.onSurfaceVariant, size = 15.sp)
}

/**
 * A ring that draws itself over about seven seconds, breathes, and turns
 * very slowly, over a soft green light rising from below, with a few motes.
 */
@Composable
fun SlowRing(modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.onSurface
    val glow = panelColors().done
    val accent = if (isPanel()) ink else MaterialTheme.colorScheme.primary
    val transition = rememberInfiniteTransition(label = "welcome")
    // Draws once, slowly, then holds: the first value comes from a one-off animation.
    val draw = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(Unit) { draw.animateTo(1f, tween(7000, easing = FastOutSlowInEasing)) }
    val turn by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(90_000, easing = LinearEasing)), label = "turn")
    val breathe by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(9_000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breathe")
    val drift by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(24_000, easing = LinearEasing)), label = "drift")
    Canvas(modifier.semantics { contentDescription = "A ring of light drawing itself slowly" }) {
        val center = Offset(size.width / 2, size.height * 0.5f)
        val radius = minOf(size.width, size.height) * 0.3f * (1f + 0.025f * breathe)
        // The light from below.
        drawRect(Brush.radialGradient(listOf(glow.copy(alpha = 0.32f + 0.1f * breathe), Color.Transparent), Offset(size.width / 2, size.height * 1.15f), size.width * 0.75f))
        drawCircle(ink.copy(alpha = 0.08f), radius, center, style = Stroke(1.5.dp.toPx()))
        val sweep = 300f * draw.value
        val topLeft = Offset(center.x - radius, center.y - radius)
        for ((width, alpha) in listOf(18f to 0.06f, 10f to 0.12f)) {
            drawArc(accent.copy(alpha = alpha), -90f + turn, sweep, false, topLeft, Size(radius * 2, radius * 2), style = Stroke(width.dp.toPx(), cap = StrokeCap.Round))
        }
        drawArc(accent, -90f + turn, sweep, false, topLeft, Size(radius * 2, radius * 2), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
        // The head of the line.
        val head = Math.toRadians((-90f + turn + sweep).toDouble())
        val at = Offset(center.x + radius * cos(head).toFloat(), center.y + radius * sin(head).toFloat())
        if (sweep > 1f) drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.5f), Color.Transparent), at, 16.dp.toPx()), 16.dp.toPx(), at)
        // Motes rising slowly through the light.
        for (index in 0 until 14) {
            val seed = index * 0.618f
            val phase = (drift + seed) % 1f
            val x = size.width * ((seed * 7.3f) % 1f)
            val y = size.height * (1.05f - phase * 1.1f)
            val wobble = 6.dp.toPx() * sin((phase * 2 * PI + index).toFloat())
            val alpha = (sin((phase * PI).toFloat()) * 0.5f * draw.value).coerceIn(0f, 1f)
            drawCircle(glow.copy(alpha = alpha), (1.2f + (index % 3)).dp.toPx(), Offset(x + wobble, y))
        }
    }
}

/** Page 2: the features, one line each. */
@Composable
private fun WelcomeWhat() {
    WelcomeTitle("What it does")
    for ((title, line) in listOf(
        "Tasks and pomodoros" to "One tap to start. Half a pomodoro is enough to begin.",
        "Earned distractions" to "Closed each morning. Work and habits open them.",
        "Real breaks" to "The screen rests with you. Calls still work.",
        "Habits" to "Yours, ticked by you or by where you go.",
        "Evening review" to "What happened today, and tomorrow's plan.",
    )) {
        ListItem(
            headlineContent = { PText(title, size = 15.sp, weight = FontWeight.Bold) },
            supportingContent = { Small(line) },
            leadingContent = { Icon(Icons.Filled.Check, contentDescription = null, tint = panelColors().done) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

/** Page 3: how a day goes, as a line of moments. */
@Composable
private fun WelcomeDay() {
    WelcomeTitle("A day with it")
    val moments = listOf(
        "Morning" to "Your plan is ready. One tap to confirm.",
        "Start a task" to "Everything goes quiet.",
        "Break" to "Away from screens. Nothing pings you.",
        "Earned time" to "Open it when you want, after a break.",
        "Evening" to "The day in a few lines, then tomorrow.",
    )
    moments.forEachIndexed { index, (title, line) ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Column(Modifier.width(20.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.padding(top = 5.dp).size(9.dp).border(1.5.dp, if (title == "Break") Color(0xFF8A7BD6) else MaterialTheme.colorScheme.onSurface,
                    if (isPanel()) MaterialTheme.shapes.extraSmall else androidx.compose.foundation.shape.CircleShape))
                if (index < moments.lastIndex) androidx.compose.material3.VerticalDivider(Modifier.weight(1f).padding(vertical = 2.dp), color = panelColors().line)
            }
            Column(Modifier.padding(start = 10.dp, bottom = 14.dp)) {
                PText(title, size = 15.sp, weight = FontWeight.Bold)
                Small(line)
            }
        }
    }
}

/**
 * A setup step's page: its title with "Setup · 2 of 6", the content
 * scrolling, and the step's buttons along the bottom.
 */
@Composable
fun SetupPage(screen: SetupScreen, onBack: (() -> Unit)?, buttons: @Composable () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    AppPage(screen.title, note = screen.step, onBack = onBack, bottomBar = {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
    }, content = content)
}

/** Skip and Next: Skip on the left, outlined; Next filled. */
@Composable
fun SkipNext(onSkip: (() -> Unit)?, next: String = "Next", nextEnabled: Boolean = true, onNext: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onSkip != null) BigButton("Skip", Modifier.weight(1f), filled = false, onClick = onSkip)
        BigButton(next, Modifier.weight(2f), enabled = nextEnabled, onClick = onNext)
    }
}

/** What the Connect step shows and does. */
class ConnectState(
    val server: String,
    val code: String,
    val status: String,
    val approveHere: Boolean,
    val connected: Boolean,
)

/** Connect: scan the panel's code, or type the address and the setup code. */
@Composable
fun ConnectContent(state: ConnectState, onServer: (String) -> Unit, onCode: (String) -> Unit, onScan: () -> Unit, onApproveHere: () -> Unit, onConnect: () -> Unit) {
    if (state.connected) {
        PanelCard("This phone") {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = panelColors().done)
                PText("Connected", Modifier.padding(start = 8.dp), size = 15.sp)
            }
        }
        return
    }
    Small("In the panel: Settings → Devices → Add a device.", Modifier.padding(bottom = 12.dp))
    BigButton("Scan the code", filled = false, onClick = onScan)
    Text(if (isPanel()) "OR TYPE IT" else "Or type it", Modifier.padding(top = 18.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
    LineField(state.server, "Server address", Modifier.fillMaxWidth(), keyboard = KeyboardType.Uri, showLabel = true, onChange = onServer)
    Gap(8.dp)
    LineField(state.code, "Setup code", Modifier.fillMaxWidth(), keyboard = KeyboardType.Ascii, showLabel = true, onDone = onConnect, onChange = onCode)
    if (state.status.isNotBlank()) Small(state.status, Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.onSurface)
    if (state.approveHere) TextButton(onClick = onApproveHere, shape = buttonShape()) { Text("Approve on this phone instead") }
}

/**
 * Permissions, grouped by what they unlock. Each row is one tap; tapping
 * its name shows the one line of why. A tick comes when the phone says it
 * is done, as you come back. The extras open behind one row.
 */
@Composable
fun PermissionsContent(done: Set<String>, shown: List<PermissionRow>, onAllow: (PermissionRow) -> Unit) {
    var why by remember { mutableStateOf<String?>(null) }
    var extras by remember { mutableStateOf(false) }
    for (group in PermissionGroup.entries) {
        val rows = shown.filter { it.group == group }
        if (rows.isEmpty()) continue
        PanelCard(group.title) {
            if (group == PermissionGroup.EXTRAS) {
                val missing = rows.count { it.key !in done }
                ListItem(
                    headlineContent = { PText(rows.joinToString(" · ") { it.label.substringBefore(" all the time") }.let { if (it.length > 44) "Location · Health · Calendar" else it }, size = 14.sp, maxLines = 2) },
                    supportingContent = { Small(if (missing == 0) "All allowed" else "Optional; skip any of them") },
                    trailingContent = { Icon(if (extras) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { extras = !extras },
                )
                AnimatedVisibility(extras) {
                    Column { rows.forEach { PermissionLine(it, it.key in done, why == it.key, { why = if (why == it.key) null else it.key }, onAllow) } }
                }
            } else rows.forEachIndexed { index, row ->
                if (index > 0) RowRule()
                PermissionLine(row, row.key in done, why == row.key, { why = if (why == row.key) null else row.key }, onAllow)
            }
        }
    }
}

@Composable
private fun PermissionLine(row: PermissionRow, done: Boolean, showWhy: Boolean, onWhy: () -> Unit, onAllow: (PermissionRow) -> Unit) {
    ListItem(
        headlineContent = { PText(row.label, size = 14.5.sp) },
        supportingContent = if (showWhy) ({ Small(row.why) }) else null,
        trailingContent = {
            AnimatedContent(done, transitionSpec = { (fadeIn(tween(500)) + scaleIn(tween(500), initialScale = 0.6f)) togetherWith fadeOut(tween(200)) }, label = "tick") { allowed ->
                if (allowed) Icon(Icons.Filled.Check, contentDescription = "Allowed", tint = panelColors().done, modifier = Modifier.size(28.dp))
                else OutlinedButton(onClick = { onAllow(row) }, shape = buttonShape(), contentPadding = ButtonDefaults.ContentPadding,
                    border = if (isPanel()) androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface) else ButtonDefaults.outlinedButtonBorder(true)) {
                    Text(if (row.step == cyou.rime.telemetry.collector.SetupStep.START) "Start" else "Allow")
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.semantics { contentDescription = "${row.label}, ${if (done) "allowed" else "not allowed"}" }.clickable(onClick = onWhy),
    )
}

/** Goals: yours, starting empty. Nothing is suggested. */
@Composable
fun GoalsContent(data: SetupData) {
    Small("The big things you want. They can serve each other.", Modifier.padding(bottom = 8.dp))
    PanelCard("Goals") {
        GoalList(data.goals, onAdd = data::addGoal, onServes = data::setServes, onRemove = data::removeGoal, empty = "Nothing yet.")
    }
}

/** Tasks: name, how often, a goal, the usual minutes; the numbers under Advanced. */
@Composable
fun TasksContent(data: SetupData) {
    Small("Concrete work that serves a goal, measured by time.", Modifier.padding(bottom = 8.dp))
    PanelCard("Tasks") {
        if (data.tasks.isEmpty()) Small("Nothing yet.", Modifier.padding(vertical = 6.dp))
        TaskList(data.tasks, data.goals, onAdd = data::addTask, onChange = data::changeTask)
    }
}

/**
 * Your habits: each tapped to put it in a group or tie it to a goal or a
 * task, in a sheet; and a new habit.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HabitLinks(data: SetupData) {
    var open by remember { mutableStateOf<Long?>(null) }
    var newHabit by remember { mutableStateOf("") }
    val habits = data.habits
    PanelCard("Habits", if (!habits.isNullOrEmpty()) "${habits.size}" else "") {
        when {
            habits == null -> PlaceholderLines(3)
            habits.isEmpty() -> Small("No habits yet.", Modifier.padding(vertical = 6.dp))
            else -> habits.forEachIndexed { index, habit ->
                if (index > 0) RowRule()
                val links = linksLine(habit, data)
                ListItem(
                    headlineContent = { PText(habit.name, size = 15.sp) },
                    supportingContent = links.takeIf { it.isNotEmpty() }?.let { { Small(it) } },
                    trailingContent = {
                        AssistChip(onClick = { open = habit.id }, label = { Text(if (habit.group.isBlank()) "+ group" else habit.group, maxLines = 1) })
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { open = habit.id },
                )
            }
        }
        Text(if (isPanel()) "NEW HABIT" else "New habit", Modifier.padding(top = 14.dp, bottom = 2.dp), style = MaterialTheme.typography.titleSmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LineField(newHabit, "Add a habit…", Modifier.weight(1f), onDone = { data.addHabit(newHabit); newHabit = "" }) { newHabit = it.take(100) }
            TextButton(onClick = { data.addHabit(newHabit); newHabit = "" }, enabled = newHabit.isNotBlank(), shape = buttonShape()) { Text("Add") }
        }
    }
    val habit = habits?.firstOrNull { it.id == open }
    if (habit != null) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { open = null }, sheetState = sheet) {
            HabitLinkSheet(habit, data)
        }
    }
}

private fun linksLine(habit: HabitDef, data: SetupData): String = listOfNotNull(
    habit.goalId?.let { id -> data.goals.firstOrNull { it.id == id }?.title?.let { "goal: $it" } },
    habit.taskId?.let { id -> data.tasks.firstOrNull { it.id == id }?.title?.let { "feeds $it" } },
).joinToString(" · ")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HabitLinkSheet(habit: HabitDef, data: SetupData) {
    var group by remember(habit.id) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(habit.name, style = MaterialTheme.typography.titleLarge)
        Small("Group")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("None", habit.group.isBlank()) { data.link(habit.id, group = "") }
            data.groups.forEach { name -> Chip(name, habit.group == name) { data.link(habit.id, group = name) } }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LineField(group, "New group, like Morning routine", Modifier.weight(1f), onDone = {
                if (group.isNotBlank()) data.link(habit.id, group = group.trim())
                group = ""
            }) { group = it.take(80) }
            TextButton(onClick = {
                if (group.isNotBlank()) data.link(habit.id, group = group.trim())
                group = ""
            }, enabled = group.isNotBlank(), shape = buttonShape()) { Text("Add") }
        }
        // Only goals and tasks the server has: a new one can be tied once it is sent.
        val goals = data.goals.filter { it.id > 0 }
        val tasks = data.tasks.filter { it.id > 0 }
        if (goals.isNotEmpty()) {
            Small("Goal")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("None", habit.goalId == null) { data.link(habit.id, goal = 0) }
                goals.forEach { goal -> Chip(goal.title, habit.goalId == goal.id) { data.link(habit.id, goal = goal.id) } }
            }
        }
        if (tasks.isNotEmpty()) {
            Small("Feeds the task")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("None", habit.taskId == null) { data.link(habit.id, task = 0) }
                tasks.forEach { task -> Chip(task.title, habit.taskId == task.id) { data.link(habit.id, task = task.id) } }
            }
        }
        if (data.goals.any { it.id < 0 } || data.tasks.any { it.id < 0 }) Small("Goals and tasks still waiting to be sent show here once they are.")
    }
}

/**
 * Earning: suggestions that all start off, calm things for a dead day as
 * chips, and every number under Advanced. Only what is switched on is saved.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EarningEditor(draft: EarnDraft, anyHabit: Boolean, data: SetupData, onAnyHabit: (Boolean) -> Unit, onChange: (EarnDraft) -> Unit) {
    var own by remember { mutableStateOf("") }
    var advanced by remember { mutableStateOf(false) }
    PanelCard("Suggestions") {
        Small("Switch on what you want.", Modifier.padding(top = 4.dp))
        SwitchRow("Open after any one habit", anyHabit) { on ->
            onAnyHabit(on)
            if (on) onChange(draft.copy(required = emptyList()))
        }
        SwitchRow("Pomodoro 25 · break 5 · 15 after 4", draft.pomodoro) { onChange(draft.withPomodoro(it)) }
        // Only when a group exists: a group's habits done open a short grayscale window.
        data.groups.forEach { group ->
            val rule = draft.groupRule(group)
            SwitchRow("$group → ${EarnDraft.GROUP_MINUTES} min grayscale, until ${EarnDraft.GROUP_UNTIL}", draft.hasRule(rule)) { onChange(draft.withRule(rule, it)) }
        }
    }
    if (!anyHabit) PanelCard("Before anything opens") {
        Small(if (draft.required.isEmpty()) "Nothing picked: any one habit opens the gate." else "All of these first.", Modifier.padding(top = 4.dp, bottom = 6.dp))
        val items = requiredOptions(data)
        if (items.isEmpty()) Small("Your habits, groups and tasks show here.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items.forEach { (item, label) -> Chip(label, draft.hasRequired(item)) { onChange(draft.withRequired(item, !draft.hasRequired(item))) } }
        }
    }
    PanelCard("Calm things for a dead day") {
        Small("Each one done opens a short grayscale window on a dead day.", Modifier.padding(top = 4.dp, bottom = 6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (EarnDraft.CALM + draft.recovery.filter { item -> EarnDraft.CALM.none { it.equals(item, ignoreCase = true) } }).forEach { item ->
                val on = draft.recovery.any { it.equals(item, ignoreCase = true) }
                Chip(item, on) { onChange(draft.withCalm(item, !on)) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LineField(own, "Your own", Modifier.weight(1f), onDone = { onChange(draft.withCalm(own, true)); own = "" }) { own = it.take(60) }
            TextButton(onClick = { onChange(draft.withCalm(own, true)); own = "" }, enabled = own.isNotBlank(), shape = buttonShape()) { Text("Add") }
        }
    }
    TextButton(onClick = { advanced = !advanced }, shape = buttonShape()) {
        Text("Advanced: all numbers")
        Icon(if (advanced) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null)
    }
    AnimatedVisibility(advanced) {
        Column {
            PanelCard("Numbers") {
                Small("Empty takes the usual value, shown greyed.", Modifier.padding(top = 4.dp))
                for ((key, value) in draft.numbers()) {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Small(EarnDraft.LABELS[key].orEmpty(), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                        LineField(if (value > 0) value.toString() else "", EarnDraft.DEFAULTS[key].toString(), Modifier.width(96.dp), keyboard = KeyboardType.Number) { text ->
                            onChange(draft.withNumber(key, text.filter(Char::isDigit).take(3).toIntOrNull() ?: 0))
                        }
                        Small(EarnDraft.UNITS[key] ?: "min", Modifier.width(72.dp).padding(start = 6.dp))
                    }
                }
            }
            RulesCard(draft, data, onChange)
        }
    }
}

/** The choices for what must be done first: groups, then habits, then tasks the server has. */
private fun requiredOptions(data: SetupData): List<Pair<EarnItemRef, String>> =
    data.groups.map { EarnItemRef(EarnItemRef.GROUP, it) to it } +
        data.habits.orEmpty().filter { it.id > 0 }.map { EarnItemRef(EarnItemRef.HABIT, it.id.toString()) to it.name } +
        data.tasks.filter { it.id > 0 }.map { EarnItemRef(EarnItemRef.TASK, it.id.toString()) to it.title }

/** Every unlock rule, each removable, and one more to add: an item, its minutes, grayscale, until. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RulesCard(draft: EarnDraft, data: SetupData, onChange: (EarnDraft) -> Unit) {
    var item by remember { mutableStateOf<EarnItemRef?>(null) }
    var minutes by remember { mutableStateOf("") }
    var grayscale by remember { mutableStateOf(true) }
    var until by remember { mutableStateOf("") }
    PanelCard("Unlock rules") {
        if (draft.rules.isEmpty()) Small("None yet.", Modifier.padding(top = 6.dp))
        draft.rules.forEach { rule ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                PText(SetupSummary.rules(draft.copy(rules = listOf(rule)), data::name).first(), Modifier.weight(1f), size = 13.5.sp)
                IconButton(onClick = { onChange(draft.withRule(rule, false)) }) { Icon(Icons.Filled.Close, contentDescription = "Remove this rule") }
            }
        }
        val options = requiredOptions(data).filter { it.first.kind != EarnItemRef.TASK }
        if (options.isNotEmpty()) {
            Small("Add one", Modifier.padding(top = 10.dp, bottom = 4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                options.forEach { (option, label) -> Chip(label, item == option) { item = if (item == option) null else option } }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LineField(minutes, "Minutes", Modifier.weight(1f), keyboard = KeyboardType.Number) { minutes = it.filter(Char::isDigit).take(3) }
                LineField(until, "Until, HH:MM", Modifier.weight(1f), keyboard = KeyboardType.Ascii) { until = it.take(5) }
            }
            SwitchRow("Grayscale", grayscale) { grayscale = it }
            val clock = until.isBlank() || Regex("([01][0-9]|2[0-3]):[0-5][0-9]").matches(until)
            val picked = item
            val count = minutes.toIntOrNull() ?: 0
            BigButton("Add rule", filled = false, enabled = picked != null && count > 0 && clock) {
                if (picked != null) onChange(draft.withRule(EarnRuleDef(picked, count, grayscale, until.trim()), true))
                item = null
                minutes = ""
                until = ""
            }
        }
    }
}

/** What turning earning on changes, what was set up, and what must be done first. */
@Composable
fun ReadyContent(draft: EarnDraft, data: SetupData, alreadyOn: Boolean) {
    PanelCard(if (alreadyOn) "Earning is on" else "What changes when you turn it on") {
        SetupSummary.changes.forEach { Small("· $it", Modifier.padding(top = 4.dp)) }
    }
    PanelCard("You set up") {
        PText(SetupSummary.setUp(data.goals.size, data.tasks.size, data.groups.size), Modifier.padding(top = 6.dp), size = 14.5.sp)
        Small(SetupSummary.required(draft, data::name), Modifier.padding(top = 4.dp))
        SetupSummary.rules(draft, data::name).forEach { Small(it, Modifier.padding(top = 2.dp)) }
        if (draft.recovery.isNotEmpty()) Small("Calm things: ${draft.recovery.joinToString(", ")}", Modifier.padding(top = 2.dp))
        if (draft.pomodoro) Small("Pomodoro 25 · break 5 · 15 after 4", Modifier.padding(top = 2.dp))
    }
}

/** A button that waits while what it sent is on its way: a small spinner in place of its words. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SendingButton(text: String, sending: Boolean, modifier: Modifier = Modifier, filled: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    if (!sending) {
        BigButton(text, modifier, filled = filled, enabled = enabled, onClick = onClick)
        return
    }
    Box(modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        if (isPanel()) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        // Material 3 Expressive's morphing loading shape.
        else LoadingIndicator(Modifier.size(40.dp))
    }
}
