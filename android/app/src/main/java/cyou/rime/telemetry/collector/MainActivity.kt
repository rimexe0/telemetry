package cyou.rime.telemetry.collector

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cyou.rime.telemetry.collector.ui.ActivityScreen
import cyou.rime.telemetry.collector.ui.BigButton
import cyou.rime.telemetry.collector.ui.HabitEditing
import cyou.rime.telemetry.collector.ui.HabitsScreen
import cyou.rime.telemetry.collector.ui.LocalNotices
import cyou.rime.telemetry.collector.ui.LookMode
import cyou.rime.telemetry.collector.ui.LookStore
import cyou.rime.telemetry.collector.ui.LookStyle
import cyou.rime.telemetry.collector.ui.Place
import cyou.rime.telemetry.collector.ui.PlaceBar
import cyou.rime.telemetry.collector.ui.RulePicker
import cyou.rime.telemetry.collector.ui.SettingsScreen
import cyou.rime.telemetry.collector.ui.Small
import cyou.rime.telemetry.collector.ui.TelemetryTheme
import cyou.rime.telemetry.collector.ui.TodayScreen
import cyou.rime.telemetry.collector.ui.buttonShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The app: four places along the bottom, as in the panel (owner 2026-11-26),
 * all drawn natively (owner 2026-11-27). Each shows at once from answers
 * saved on the phone and keeps working while the server is down; changes
 * are saved on the phone first and sent when the server can be reached
 * ([HabitTicks], [HabitEdits], [SettingsQueue]). Activity and Settings
 * reach the owner's routes with this phone's panel session ([OwnerApi]).
 * Each place keeps its state in memory, so switching never reloads it.
 * Setup on first run and the setup strip stay as they were.
 */
class MainActivity : ComponentActivity() {
    companion object {
        private const val REFRESH_MS = 60_000L
        /** An answer fetched or confirmed this recently is not fetched again. */
        private val RECENT: Duration = Duration.ofSeconds(45)
        /** The year's heatmap is fetched at most this often. */
        private val YEAR_EVERY: Duration = Duration.ofMinutes(10)
        /** Goals, tasks and plans are fetched at most this often while Today is open. */
        private val EARN_EVERY: Duration = Duration.ofMinutes(5)
        /** Opens the running session (the live notification, the widget). */
        const val OPEN_SESSION = "cyou.rime.telemetry.collector.OPEN_SESSION"
        /** Opens the tasks and goals (from the plan screen). */
        const val OPEN_TASKS = "cyou.rime.telemetry.collector.OPEN_TASKS"
    }

    /** Short notices, said once at the bottom. */
    private val notices = SnackbarHostState()
    /** Goals, tasks and habits as Settings links them. */
    private lateinit var setupData: SetupData

    /** Activity's answers, kept for the life of the screen so a tab switch never reloads them. */
    private lateinit var activity: ActivityData
    /** Settings' values and the changes waiting to be sent, kept for the life of the screen. */
    private lateinit var settings: SettingsData

    private var place by mutableStateOf(Place.TODAY)
    // Kept in memory for the life of the app, so each place shows at once on every visit.
    private var saved by mutableStateOf(HomeMemory.memory.current ?: Saved(null, null, null, null, emptyList()))
    /** Null until the first try; false while the server can't be reached. */
    private var reachable by mutableStateOf<Boolean?>(null)
    private var savedAt by mutableStateOf<Instant?>(null)
    private var paired by mutableStateOf(true)
    private var removed by mutableStateOf(false)
    private var attention by mutableStateOf<SetupStep?>(null)
    private var notice by mutableStateOf<String?>(null)
    /** Why an edit on the Habits screen was refused, once. */
    private var editNotice by mutableStateOf<String?>(null)
    private var doorNotice by mutableStateOf<String?>(null)
    /** A door asked for or cancelled here that the server has not answered yet. */
    private var doorPending by mutableStateOf(DoorPending())
    /** The habit whose rule is being picked on the Habits place, or null. */
    private var pickingRule by mutableStateOf<Long?>(null)
    /** Edit mode on the Habits place, kept while a rule's place is picked. */
    private var habitsEditMode by mutableStateOf(false)

    /** Earn actions waiting to be sent, shown at once on top of the saved state. */
    private var earnActions by mutableStateOf<List<EarnAction>>(emptyList())
    private var earnNotice by mutableStateOf<String?>(null)
    /** The running session full screen. */
    private var sessionOpen by mutableStateOf(false)
    /** Tasks and goals, edited in place. */
    private var tasksOpen by mutableStateOf(false)
    private var goals by mutableStateOf<List<GoalDef>>(emptyList())
    private var taskDefs by mutableStateOf<List<TaskDef>>(emptyList())
    private var earnFetchedAt: Instant = Instant.EPOCH

    private var yearFetchedAt: Instant = Instant.EPOCH
    /** One talk with the server at a time, so a fetch never lands over an edit just sent. */
    private val talking = Mutex()
    private var sending: Job? = null
    private var sendAgain = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT), SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) SetupLink.apply(this, intent)
        activity = ActivityData(applicationContext, lifecycleScope)
        activity.prune()
        settings = SettingsData(applicationContext, lifecycleScope)
        setupData = SetupData(applicationContext, lifecycleScope)
        // What the panel's web view kept on the phone is no longer used.
        if (savedInstanceState == null) lifecycleScope.launch(Dispatchers.IO) {
            runCatching { java.io.File(cacheDir, "panel-files").deleteRecursively() }
            runCatching { java.io.File(dataDir, "app_webview").deleteRecursively() }
            runCatching { deleteSharedPreferences("telemetry-panel-files") }
        }
        DeliveryConfig(this).let { config ->
            paired = config.token() != null
            removed = config.removed
        }
        // The saved copy at once; the server is asked after.
        reload()
        setContent { TelemetryTheme { App() } }
        CollectionStarter.ensureRunning(this)
        if (savedInstanceState == null && (SetupActivity.firstRun(this) || SetupActivity.needsSetup(this))) openSetup(null)
        if (savedInstanceState == null) route(intent)
        if (savedInstanceState == null) debugOpen(intent)

        // A tick from the home-screen widget shows here at once.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                HabitWidgets.version.collect { reload() }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    check()
                    delay(REFRESH_MS)
                }
            }
        }
    }

    // A setup link or a notification while the app is open.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        SetupLink.apply(this, intent)
        // The widget's head opens Today.
        if (intent.action == HabitWidgets.OPEN_TODAY) place = Place.TODAY
        route(intent)
        if (SetupActivity.needsSetup(this)) openSetup(null)
        debugOpen(intent)
    }

    private fun route(intent: Intent?) {
        when (intent?.action) {
            OPEN_SESSION -> {
                place = Place.TODAY
                sessionOpen = true
            }
            OPEN_TASKS -> {
                place = Place.TODAY
                tasksOpen = true
            }
        }
    }

    /** Reads the saved answers and the queues again; what has not changed comes from memory. */
    private fun reload() {
        saved = Saved.read(this)
        savedAt = NowCache.read(this)?.fetchedAt
        HabitTicks.takeNotice(this)?.let { notice = it }
        HabitEdits.takeNotice(this)?.let { editNotice = it }
        doorPending = Door.pending(this)
        Door.takeNotice(this)?.let { doorNotice = it }
        earnActions = EarnActions.queue(this).entries()
        EarnRuntime.apply(this)
        EarnActions.takeNotice(this)?.let { earnNotice = it }
        goals = EarnLocal.goals(EarnCache.goals(this), earnActions).orEmpty()
        taskDefs = EarnLocal.tasks(EarnCache.tasks(this) ?: EarnLocal.tasksFromState(Earn.parse(saved.nowJson)), earnActions).orEmpty()
    }

    /** Pairing, the strip, the waiting ticks, and fresh answers to save. */
    private suspend fun check() {
        // Whether a newer release is out, on its own so it never holds anything up.
        lifecycleScope.launch(Dispatchers.IO) { AppUpdate.check(applicationContext, AppUpdate.OPEN_EVERY) }
        val config = DeliveryConfig(this)
        if (config.token() == null) {
            paired = false
            removed = config.removed
            return
        }
        paired = true
        attention = SetupStep.missing(SetupActivity.syncDone(this)).firstOrNull()
        val wantYear = place == Place.HABITS || saved.year == null || Duration.between(yearFetchedAt, Instant.now()) >= YEAR_EVERY
        reachable = talking.withLock { withContext(Dispatchers.IO) {
            runCatching { HabitEdits.flush(this@MainActivity) }
            runCatching { HabitTicks.flush(this@MainActivity) }
            runCatching { EarnActions.flush(this@MainActivity) }
            runCatching { Door.flush(this@MainActivity) }
            // Keeps the policy the block screen reads fresh while the app is open; an answer
            // the collection service's waiting request just confirmed is not fetched again.
            val fresh = NowCache.fresh(this@MainActivity, RECENT) || runCatching { NowCache.refresh(this@MainActivity) }.getOrNull() != null
            if (fresh) {
                runCatching { HabitCache.refresh(this@MainActivity, HabitCache.LIST) }
                runCatching { HabitCache.refresh(this@MainActivity, HabitCache.WEEK) }
                if (wantYear && runCatching { HabitCache.refresh(this@MainActivity, HabitCache.YEAR) }.getOrDefault(false)) yearFetchedAt = Instant.now()
                if (Earn.enabled(NowCache.read(this@MainActivity)?.json) && (tasksOpen || Duration.between(earnFetchedAt, Instant.now()) >= EARN_EVERY)) {
                    val day = HomeState.day(Saved.read(this@MainActivity), Instant.now(), ZoneId.systemDefault())
                    runCatching { EarnActions.refresh(this@MainActivity, day, runCatching { java.time.LocalDate.parse(day).plusDays(1).toString() }.getOrNull()) }
                    earnFetchedAt = Instant.now()
                }
            }
            // Read here, off the main thread, so reload() finds it in memory.
            runCatching { HomeMemory.read(this@MainActivity) }
            fresh
        } }
        reload()
        if (place == Place.ACTIVITY) activity.show()
        // Settings' values stay fresh, and a change made offline (here or in setup) goes once the server can be reached.
        if (place == Place.SETTINGS) settings.show() else settings.flush()
        if (place == Place.SETTINGS) setupData.reload()
    }

    /**
     * An edit on the Habits screen: saved on the phone and on the screen at
     * once, then sent. One that can't be sent now waits in [HabitEdits] and
     * goes with the next check.
     */
    private fun edit(record: (EditQueue) -> Unit) {
        record(HabitEdits.queue(this))
        editNotice = null
        reload()
        if (sending?.isActive == true) {
            sendAgain = true
            return
        }
        sending = lifecycleScope.launch {
            do {
                sendAgain = false
                talking.withLock {
                    withContext(Dispatchers.IO) {
                        val flushed = runCatching { HabitEdits.flush(this@MainActivity) }.getOrNull()
                        if (flushed != null && flushed.sent > 0) {
                            // Today's names and the year's bands follow the edit.
                            runCatching { NowCache.refresh(this@MainActivity) }
                            runCatching { HabitCache.refresh(this@MainActivity, HabitCache.LIST) }
                            runCatching { HabitCache.refresh(this@MainActivity, HabitCache.WEEK) }
                            if (runCatching { HabitCache.refresh(this@MainActivity, HabitCache.YEAR) }.getOrDefault(false)) yearFetchedAt = Instant.now()
                        }
                        runCatching { HomeMemory.read(this@MainActivity) }
                    }
                }
                reload()
            } while (sendAgain)
        }
    }

    /** A tick or untick: on the screen and saved at once, sent when the server can be reached. */
    private fun tick(habitId: Long, day: String, done: Boolean) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { HabitTicks.record(this@MainActivity, habitId, day, done) }
            reload()
            withContext(Dispatchers.IO) {
                runCatching { HabitTicks.flush(this@MainActivity) }
                runCatching { HabitCache.refresh(this@MainActivity, HabitCache.WEEK) }
            }
            reload()
        }
    }

    /** An earn action: on the screen at once, sent when the server can be reached ([EarnRuntime]). */
    private fun earn(record: () -> Unit) {
        record()
        earnNotice = null
        reload()
        lifecycleScope.launch {
            // EarnRuntime sends it; the fresh state follows shortly.
            delay(2_500)
            reload()
            check()
        }
    }

    private val earnHandlers by lazy {
        cyou.rime.telemetry.collector.ui.EarnHandlers(
            start = { id -> earn { EarnActions.startWork(this, id) }; sessionOpen = true },
            openWindow = { earn { EarnActions.startWindow(this) } },
            openSession = { sessionOpen = true },
            recovery = { item -> earn { EarnActions.recovery(this, item) } },
            editTasks = { tasksOpen = true },
            plan = { startActivity(PlanActivity.today(this)) },
            review = { startActivity(PlanActivity.evening(this)) },
        )
    }

    private val sessionHandlers by lazy {
        cyou.rime.telemetry.collector.ui.SessionHandlers(
            close = { sessionOpen = false },
            done = { session -> earn { EarnActions.stop(this, session.id, done = true) } },
            stop = { session -> earn { EarnActions.stop(this, session.id, done = false) } },
            answer = { id, value -> earn { EarnActions.answer(this, id, value) } },
        )
    }

    private val taskEditing by lazy {
        cyou.rime.telemetry.collector.ui.TaskEditing(
            addGoal = { title -> earn { EarnActions.addGoal(this, title) } },
            changeGoal = { id, change -> earn { EarnActions.changeGoal(this, id, change) } },
            addTask = { task -> earn { EarnActions.addTask(this, task) } },
            changeTask = { id, change -> earn { EarnActions.changeTask(this, id, change) } },
        )
    }

    /** Off the screen at once; the cancel is sent until the server has it ([Door.cancelHere]). */
    private fun cancelDoor(id: Long) {
        doorNotice = null
        Door.cancelHere(this, id)
        reload()
    }

    private fun select(next: Place) {
        val again = next == place
        place = next
        if (next == Place.ACTIVITY) activity.show()
        if (next == Place.SETTINGS) {
            // Tapping Settings again goes back to its list.
            if (again && settings.page != null) settings.open(null) else settings.show()
            setupData.refresh()
        }
    }

    private fun openSetup(step: SetupStep?) = startActivity(SetupActivity.intent(this, step))

    private val habitEditing = HabitEditing(
        rename = { id, name -> edit { it.change(id, name = name) } },
        weekdays = { id, days -> edit { it.change(id, weekdays = days) } },
        archive = { id, archived -> edit { it.change(id, archived = archived) } },
        add = { name -> edit { it.addHabit(name) } },
        reasons = { reasons -> edit { it.reasons(reasons) } },
        pickRule = { id -> pickingRule = id },
        clearRule = { id -> edit { it.change(id, clearRule = true) } },
        fixDay = { id, day, done -> fixDay(id, day, done) },
    )

    /** Sets right a settled day's habit: on the screen and saved at once, sent when the server can be reached. */
    private fun fixDay(habitId: Long, day: String, done: Boolean) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { HabitTicks.fix(this@MainActivity, habitId, day, done) }
            reload()
            withContext(Dispatchers.IO) {
                runCatching { HabitTicks.flush(this@MainActivity) }
                runCatching { HabitCache.refresh(this@MainActivity, HabitCache.YEAR) }
                runCatching { HabitCache.refresh(this@MainActivity, HabitCache.WEEK) }
            }
            reload()
        }
    }

    @Composable
    private fun App() {
        val zone = ZoneId.systemDefault()
        var now by remember { mutableStateOf(Instant.now()) }
        val today = remember(saved, now, doorPending) { HomeState.today(saved, now, zone, doorPending) }
        val earnState = remember(saved, earnActions, now) { EarnLocal.apply(Earn.parse(saved.nowJson), earnActions, now)?.takeIf { it.enabled } }
        val running = earnState?.session != null
        // Seconds while a door waits or a session runs, so the countdown moves; else every half minute.
        LaunchedEffect(today.door != null, running) {
            while (true) {
                delay(if (today.door != null || running) 1_000L else 30_000L)
                now = Instant.now()
            }
        }
        val session = earnState?.session
        // Once the session and its break are over, Today shows again.
        LaunchedEffect(session == null) { if (session == null) sessionOpen = false }
        if (sessionOpen && session != null && earnState != null) {
            cyou.rime.telemetry.collector.ui.SessionScreen(earnState, session, earnState.question, now, sessionHandlers)
            return
        }
        // Short notices go to the snackbar, said once; lasting states stay on their cards.
        CompositionLocalProvider(LocalNotices provides notices) {
            Scaffold(
                topBar = {
                    attention?.takeIf { paired && !tasksOpen }?.let { step ->
                        // One line, only while setup needs something; it opens that step.
                        Surface(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
                            Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(start = 16.dp, end = 4.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text("Setup needs attention", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = { openSetup(step) }, shape = buttonShape()) { Text("Fix") }
                            }
                        }
                    }
                },
                bottomBar = { if (paired && !tasksOpen) PlaceBar(place) { select(it) } },
                snackbarHost = { SnackbarHost(notices) },
                containerColor = MaterialTheme.colorScheme.background,
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    if (!paired) {
                        NotPaired()
                        return@Box
                    }
                    if (tasksOpen) {
                        BackHandler { tasksOpen = false }
                        cyou.rime.telemetry.collector.ui.TasksScreen(goals, taskDefs, earnNotice, taskEditing) { tasksOpen = false }
                        return@Box
                    }
                    Places(today, earnState, now, zone)
                    // A settings change the server refused after it was saved here, said once.
                    if (place != Place.SETTINGS) cyou.rime.telemetry.collector.ui.Notice(settings.refusal)
                }
            }
        }
    }

    @Composable
    private fun Places(today: TodayState, earnState: EarnState?, now: Instant, zone: ZoneId) {
        // Back from a Settings page goes to its list (SettingsScreen); from a place, to Today.
        BackHandler(enabled = place != Place.TODAY) { place = Place.TODAY }
        val stale = if (reachable == false) TodayText.saved(savedAt, now, zone) else null
        // Until the first try is over, what is not saved yet is waited for, not unknown.
        val waiting = reachable == null
        // Each place keeps its scroll and its open parts while another is shown.
        val kept = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        kept.SaveableStateProvider(place.name) { when (place) {
            Place.TODAY -> TodayScreen(
                state = today,
                dateLabel = DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK).format(now.atZone(zone)),
                stale = stale,
                notice = notice,
                doorNotice = doorNotice,
                zone = zone,
                onTick = { id, done -> if (today.ticksOpen) tick(id, today.day, done) },
                onCancelDoor = ::cancelDoor,
                ruleLines = remember(today, now) { ruleLines(today.habits, HabitRuleWatch.latest(this@MainActivity), now, zone) },
                waiting = waiting,
                earn = earnState,
                earnHandlers = earnHandlers,
                earnNotice = earnNotice,
                eveningReview = now.atZone(zone).hour >= 18 || now.atZone(zone).hour < 4,
                now = now,
            )
            Place.HABITS -> {
                val habitsState = remember(saved, now) { HomeState.habits(saved, now, zone) }
                val picking = pickingRule?.let { id -> habitsState.habits?.firstOrNull { it.id == id } }
                if (picking != null) {
                    RulePicker(picking.name, picking.rule, remember(picking.id) { HabitRuleWatch.latest(this@MainActivity) },
                        onSave = { rule ->
                            pickingRule = null
                            edit { it.change(picking.id, rule = rule) }
                        },
                        onCancel = { pickingRule = null })
                } else HabitsScreen(
                    state = habitsState,
                    stale = stale,
                    notice = editNotice,
                    editing = habitEditing,
                    editMode = habitsEditMode,
                    onEditMode = { habitsEditMode = it },
                    waiting = waiting,
                    ruleLines = remember(habitsState, today, now) { habitRuleLines(habitsState.habits, today.habits, HabitRuleWatch.latest(this@MainActivity), now, zone) },
                )
            }
            Place.ACTIVITY -> ActivityScreen(activity, now, zone)
            Place.SETTINGS -> SettingsScreen(settings, now, zone, setupData, settingsLinks)
        } }
    }

    private val settingsLinks by lazy {
        cyou.rime.telemetry.collector.ui.SettingsLinks(
            permissions = { startActivity(SetupActivity.intent(this, SetupStep.BLOCKING)) },
            phone = { section -> startActivity(SettingsActivity.intent(this, section)) },
            welcome = { startActivity(SetupActivity.welcome(this)) },
            setup = { startActivity(SetupActivity.again(this)) },
            tasks = { tasksOpen = true },
        )
    }

    @Composable
    private fun NotPaired() {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp), verticalArrangement = Arrangement.Center) {
            if (removed) {
                Text("This phone was removed from Telemetry", style = MaterialTheme.typography.headlineSmall)
                Small("It was removed in the panel. Connect it again with a new setup code; what it recorded meanwhile is kept.", Modifier.padding(top = 8.dp, bottom = 16.dp))
            } else {
                Text("This phone isn't connected yet", style = MaterialTheme.typography.headlineSmall)
                Small("Finish setting it up to open Telemetry here.", Modifier.padding(top = 8.dp, bottom = 16.dp))
            }
            BigButton("Set up") { openSetup(SetupStep.PAIR) }
            TextButton(onClick = { startActivity(SettingsActivity.intent(this@MainActivity, null)) }, Modifier.padding(top = 8.dp), shape = buttonShape()) { Text("Phone settings") }
        }
    }

    /**
     * Debug builds only, to look at every screen from adb without losing the
     * pairing: debug_setup=WELCOME|CONNECT|…|READY opens that screen of the
     * welcome and setup as it looks, debug_look=panel|you and
     * debug_mode=light|dark|system set the look, debug_place opens a place,
     * debug_page a Settings page, debug_tasks the tasks, debug_break the break
 * screen, debug_update=r98 shows that release as ready (blank: as really seen).
     */
    private fun debugOpen(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return
        val look = LookStore.read(this)
        val style = LookStyle.of(intent.getStringExtra("debug_look"))
        val mode = LookMode.of(intent.getStringExtra("debug_mode"))
        if (style != null || mode != null) LookStore.save(this, look.copy(style = style ?: look.style, mode = mode ?: look.mode))
        intent.getStringExtra("debug_place")?.let { name -> Place.entries.firstOrNull { it.name == name }?.let { select(it) } }
        intent.getStringExtra("debug_page")?.let { name ->
            place = Place.SETTINGS
            settings.open(SettingsPage.entries.firstOrNull { it.name == name })
        }
        if (intent.hasExtra("debug_update")) AppUpdate.debugFake(this, intent.getStringExtra("debug_update"))
        if (intent.hasExtra("debug_tasks")) tasksOpen = intent.getBooleanExtra("debug_tasks", false)
        when (intent.getStringExtra("debug_plan")) {
            "morning" -> startActivity(PlanActivity.today(this))
            "evening" -> startActivity(PlanActivity.evening(this))
        }
        // debug_break=N shows the break screen for a made-up break of N seconds, debug_break_from=0..1
        // of the way through; debug_break_drops=task,task,other,... paints those drops (made-up ones
        // without it); debug_break_plain=true draws the drops as phones before Android 13 do.
        if (intent.hasExtra("debug_break")) {
            val drops = intent.getStringExtra("debug_break_drops")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            BreakScreen.debug(this, intent.getIntExtra("debug_break", 60), intent.getFloatExtra("debug_break_from", 0f), intent.getBooleanExtra("debug_break_plain", false), drops)
        }
        intent.getStringExtra("debug_setup")?.let { screen ->
            startActivity(Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_DEBUG_SCREEN, screen))
        }
    }
}
