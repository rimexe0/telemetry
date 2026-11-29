package cyou.rime.telemetry.collector

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.ceil

// The `earn` object of /v1/device/now and /v1/earn/today
// (docs/tasks-and-pomodoro.md): today's tasks with their levels, the gate,
// the bank, free mode, the running session, the unanswered question and the
// dead day's calm things.

/** One task in today's plan, with its three levels. */
data class EarnTask(
    val id: Long,
    val title: String,
    val goal: String,
    /** The day's target in minutes (level 3). */
    val target: Int,
    val worked: Double,
    /** 0 before level 1, up to 3. */
    val level: Int,
    /** The minutes each level is reached at: L1, L2, L3. */
    val levels: List<Int>,
    /** Minutes of work to the next level; 0 when done. */
    val nextLevelIn: Double,
    val done: Boolean,
    val started: Boolean,
    /** The task's range and kind, as the server sends them with the state. */
    val min: Int = 0,
    val max: Int = 0,
    val kind: String = "",
    val goalId: Long? = null,
)

data class EarnGate(val met: Boolean, val needs: List<String>)

/** Minutes that run out at a time of day. */
data class BankExpiry(val minutes: Double, val at: Instant?, val grayscale: Boolean)

data class EarnBank(val minutes: Double, val grayscaleMinutes: Double, val expires: List<BankExpiry>) {
    /** Everything that can be opened now, colour and grayscale. */
    val total: Double get() = minutes + grayscaleMinutes
}

/** A session (pomodoro): work on a task, a window from the bank, or free time. */
data class EarnSession(
    val id: Long,
    /** "work", "window" or "free". */
    val kind: String,
    val taskId: Long?,
    /** "work", "wind_down", "open" (window or free) or "break". */
    val phase: String,
    val startedAt: Instant?,
    val workEnd: Instant?,
    val breakEnd: Instant?,
    /** Shown as half a pomodoro until it silently becomes a full one. */
    val half: Boolean,
    val phaseEnd: Instant?,
    /** The day's how-many-th work session. */
    val number: Int,
    val longBreak: Boolean,
    val grayscale: Boolean = false,
    /** Started on this phone and not yet known to the server. */
    val local: Boolean = false,
    /** When the wind-down starts; the open end when there is none (a half pomodoro, a window). */
    val windDownAt: Instant? = null,
    /** The task's title, as the server names it. */
    val task: String = "",
    /** What each stretch of the pomodoro was mostly spent on, for the break's painting ([BreakPainting]). */
    val drops: List<String> = emptyList(),
) {
    val working: Boolean get() = phase == "work" || phase == "wind_down"
    val windDown: Boolean get() = phase == "wind_down"
    val resting: Boolean get() = phase == "break"
    val open: Boolean get() = !working && !resting
}

/** One thing the session saw, with its minutes. */
data class SeenItem(val name: String, val minutes: Double, val kind: String = "", val onTask: Boolean? = null)

/** The session insights (deterministic, from the server). */
data class SessionInsights(
    val items: List<SeenItem>,
    /** Share of the session on the task's learned targets, 0..1; null when unknown. */
    val shareOnTask: Double?,
    /** Distraction attempts that were covered. */
    val coveredAttempts: Int,
    /** The biggest item that is not a known target. */
    val rabbitHole: SeenItem?,
    /** Minutes on distractions that were covered. */
    val distractionMinutes: Double = 0.0,
    /** Nothing was recorded for the session (unknown, not idle). */
    val missing: Boolean = false,
)

/** "Was this for <task>?" for a session not answered yet. */
data class EarnQuestion(val sessionId: Long, val task: String, val seen: List<SeenItem>, val insights: SessionInsights?)

data class RecoveryItem(val item: String, val done: Boolean)

/** The normalized earn settings the server sends. */
data class EarnSettings(
    val workMinutes: Int = 25,
    val breakMinutes: Int = 5,
    val longBreakMinutes: Int = 15,
    val longBreakEvery: Int = 4,
    val freeMinutes: Int = 25,
    val freeBreakMinutes: Int = 5,
    val windDownMinutes: Int = 2,
    val windowMinutes: Int = 12,
    val recoveryMinutes: Int = 6,
)

data class EarnState(
    val enabled: Boolean,
    val day: String,
    val dead: Boolean,
    val confirmed: Boolean,
    val tasks: List<EarnTask>,
    val gate: EarnGate,
    val bank: EarnBank,
    val free: Boolean,
    val session: EarnSession?,
    val question: EarnQuestion?,
    val recovery: List<RecoveryItem>,
    val settings: EarnSettings,
    /** The plan is the system's suggestion, not confirmed. */
    val suggested: Boolean = false,
    /** Whether a window can open now, and why not. */
    val canOpen: Boolean? = null,
    val openReason: String = "",
    /** Today's plan as the server holds it. */
    val plan: org.json.JSONObject? = null,
) {
    /** Every task of the plan is done and the day is not dead. */
    val allDone: Boolean get() = tasks.isNotEmpty() && tasks.all { it.done }
}

object Earn {
    /** The `earn` object in a /v1/device/now body, or null when the server sends none. */
    fun parse(json: String?): EarnState? {
        if (json == null) return null
        return runCatching { JSONObject(json).optJSONObject("earn")?.let(::fromObject) }.getOrNull()
    }

    /** True when the saved answer has earn switched on: the budget, door and emergency are then not shown. */
    fun enabled(json: String?): Boolean = parse(json)?.enabled == true

    fun fromObject(earn: JSONObject): EarnState {
        val gate = earn.optJSONObject("gate") ?: JSONObject()
        val bank = earn.optJSONObject("bank") ?: JSONObject()
        return EarnState(
            enabled = earn.optBoolean("enabled"),
            day = earn.optString("day"),
            dead = earn.optBoolean("dead"),
            confirmed = earn.optBoolean("confirmed"),
            tasks = objects(earn.optJSONArray("tasks")).map(::task),
            gate = EarnGate(gate.optBoolean("met", true), needs(gate.optJSONArray("needs"))),
            bank = EarnBank(
                minutes = bank.optDouble("minutes", 0.0).finite(),
                grayscaleMinutes = bank.optDouble("grayscale_minutes", 0.0).finite(),
                // A credit's expiry is its `expires`; its `at` is when it was earned.
                expires = objects(bank.optJSONArray("expires")).map {
                    BankExpiry(it.optDouble("minutes", 0.0).finite(), instant(it, "expires") ?: instant(it, "until") ?: instant(it, "at"), it.optBoolean("grayscale"))
                },
            ),
            free = earn.optBoolean("free"),
            session = earn.optJSONObject("session")?.let(::session),
            question = earn.optJSONObject("question")?.let(::question),
            recovery = objects(earn.optJSONArray("recovery")).map { RecoveryItem(it.optString("item"), it.optBoolean("done")) }.filter { it.item.isNotBlank() },
            settings = settings(earn.optJSONObject("settings")),
            suggested = earn.optBoolean("suggested"),
            canOpen = if (earn.has("can_open") && !earn.isNull("can_open")) earn.optBoolean("can_open") else null,
            openReason = earn.optString("open_reason"),
            plan = earn.optJSONObject("plan"),
        )
    }

    fun task(item: JSONObject): EarnTask {
        val levels = item.optJSONArray("levels")?.let { array -> (0 until array.length()).map { array.optInt(it) } }.orEmpty()
        return EarnTask(
            id = item.optLong("id"),
            title = item.optString("title"),
            goal = item.optString("goal"),
            target = item.optInt("target"),
            worked = item.optDouble("worked", 0.0).finite(),
            level = item.optInt("level").coerceIn(0, 3),
            levels = levels,
            nextLevelIn = item.optDouble("next_level_in", 0.0).finite(),
            done = item.optBoolean("done"),
            started = item.optBoolean("started"),
            min = item.optInt("min"),
            max = item.optInt("max"),
            kind = item.optString("kind"),
            goalId = if (item.has("goal_id") && !item.isNull("goal_id")) item.optLong("goal_id") else null,
        )
    }

    fun session(item: JSONObject): EarnSession = EarnSession(
        id = item.optLong("id"),
        kind = item.optString("kind"),
        taskId = if (item.has("task_id") && !item.isNull("task_id")) item.optLong("task_id") else null,
        phase = item.optString("phase").ifBlank { if (item.optString("kind") == "work") "work" else "open" },
        startedAt = instant(item, "started_at"),
        workEnd = instant(item, "work_end"),
        breakEnd = instant(item, "break_end"),
        half = item.optBoolean("half"),
        phaseEnd = instant(item, "phase_end"),
        number = item.optInt("number"),
        longBreak = item.optBoolean("long_break"),
        grayscale = item.optBoolean("grayscale"),
        windDownAt = instant(item, "wind_down"),
        task = item.optString("task"),
        drops = item.optJSONArray("drops")?.let { array -> (0 until array.length()).map { array.optString(it).trim() } }.orEmpty(),
    )

    fun question(item: JSONObject): EarnQuestion = EarnQuestion(
        sessionId = item.optLong("session_id"),
        task = item.optString("task"),
        seen = seen(item.optJSONArray("seen")),
        insights = item.optJSONObject("insights")?.let(::insights),
    )

    /**
     * The insights, read leniently: the minutes per app, site and thread
     * (`items`, else `apps`/`sites`/`threads`), the share on the task, the
     * covered attempts and the rabbit hole.
     */
    fun insights(item: JSONObject): SessionInsights {
        val items = seen(item.optJSONArray("seen")).ifEmpty { seen(item.optJSONArray("items")) }.ifEmpty {
            listOf("apps", "sites", "threads").flatMap { kind -> seen(item.optJSONArray(kind), kind.removeSuffix("s")) }
                .sortedByDescending { it.minutes }
        }
        val share = listOf("share_on_task", "on_task_share", "share").firstNotNullOfOrNull { key ->
            if (item.has(key) && !item.isNull(key)) item.optDouble(key).takeIf { it.isFinite() } else null
        }?.let { if (it > 1.0) it / 100.0 else it }
        val covered = item.optJSONArray("covered")?.length() ?: item.optInt("covered_attempts", item.optInt("covered"))
        val rabbit = item.opt("rabbit_hole")
        return SessionInsights(
            items = items,
            shareOnTask = share,
            coveredAttempts = covered,
            rabbitHole = when (rabbit) {
                is JSONObject -> SeenItem(rabbit.optString("name"), rabbit.optDouble("minutes", 0.0).finite(), rabbit.optString("kind"))
                    .takeIf { it.name.isNotBlank() }
                is String -> rabbit.takeIf { it.isNotBlank() }?.let { SeenItem(it, 0.0) }
                else -> null
            },
            distractionMinutes = item.optDouble("distraction_minutes", 0.0).finite(),
            missing = item.optBoolean("missing"),
        )
    }

    fun settings(item: JSONObject?): EarnSettings {
        val json = item ?: JSONObject()
        val defaults = EarnSettings()
        val work = json.optInt("work_minutes").takeIf { it > 0 } ?: defaults.workMinutes
        val brk = json.optInt("break_minutes").takeIf { it > 0 } ?: defaults.breakMinutes
        val window = json.optInt("window_minutes").takeIf { it > 0 } ?: (work / 2)
        return EarnSettings(
            workMinutes = work,
            breakMinutes = brk,
            longBreakMinutes = json.optInt("long_break_minutes").takeIf { it > 0 } ?: defaults.longBreakMinutes,
            longBreakEvery = json.optInt("long_break_every").takeIf { it > 0 } ?: defaults.longBreakEvery,
            freeMinutes = json.optInt("free_minutes").takeIf { it > 0 } ?: work,
            freeBreakMinutes = json.optInt("free_break_minutes").takeIf { it > 0 } ?: brk,
            windDownMinutes = json.optInt("wind_down_minutes").takeIf { it > 0 } ?: defaults.windDownMinutes,
            windowMinutes = window,
            recoveryMinutes = json.optInt("recovery_minutes").takeIf { it > 0 } ?: (window / 2),
        )
    }

    private fun seen(array: JSONArray?, kind: String = ""): List<SeenItem> = objects(array).mapNotNull { item ->
        val name = item.optString("name").ifBlank { item.optString("title") }.ifBlank { item.optString("app") }.ifBlank { item.optString("domain") }
        if (name.isBlank()) null else SeenItem(
            name, item.optDouble("minutes", 0.0).finite(), item.optString("kind").ifBlank { kind },
            when {
                item.has("known") && !item.isNull("known") -> item.optBoolean("known")
                item.has("on_task") && !item.isNull("on_task") -> item.optBoolean("on_task")
                item.has("target") -> item.optBoolean("target")
                else -> null
            },
        )
    }

    /** A gate's needs: plain words, or items (`{"kind","id","title"}`) named by their title. */
    private fun needs(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            when (val need = array.opt(index)) {
                is String -> need.takeIf { it.isNotBlank() }
                is JSONObject -> need.optString("title").ifBlank { need.optString("name") }.ifBlank { need.optString("id") }.takeIf { it.isNotBlank() }
                else -> null
            }
        }
    }

    internal fun instant(json: JSONObject, key: String): Instant? {
        if (!json.has(key) || json.isNull(key)) return null
        val text = json.optString(key).ifBlank { return null }
        return runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull() ?: runCatching { Instant.parse(text) }.getOrNull()
    }

    internal fun objects(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optJSONObject(it) }

    private fun Double.finite(): Double = if (isFinite()) this else 0.0
}

/**
 * The words for tasks, levels and sessions. They say what the next unlock
 * takes in pomodoros, never the minutes-per-minute ratio, and never promote
 * stopping (docs/tasks-and-pomodoro.md).
 */
object EarnText {
    /** "Half a pomodoro → first unlock", "One more pomodoro → next unlock", "Done for today". */
    fun nextUnlock(task: EarnTask, settings: EarnSettings): String {
        if (task.done || task.level >= 3) return "Done for today"
        val work = settings.workMinutes.coerceAtLeast(1)
        val left = task.nextLevelIn.coerceAtLeast(0.0)
        if (task.level == 0) {
            return if (left <= work / 2.0 + 0.5) "Half a pomodoro → first unlock" else "${pomodoros(left, work)} → first unlock"
        }
        val target = if (task.level == 2) "the last unlock" else "next unlock"
        return "${pomodoros(left, work)} → $target"
    }

    /** "One more pomodoro", "2 more pomodoros", "A few minutes more". */
    fun pomodoros(minutes: Double, work: Int): String {
        if (minutes <= 0.0) return "A few minutes more"
        val count = ceil(minutes / work).toInt().coerceAtLeast(1)
        return if (count == 1) "One more pomodoro" else "$count more pomodoros"
    }

    /**
     * How far the level bar is filled, 0..1: one third per level reached and
     * the way to the next level inside its third. It shows levels, not time.
     */
    fun levelShare(task: EarnTask): Float {
        if (task.done || task.level >= 3) return 1f
        val levels = task.levels
        val from = if (task.level == 0) 0.0 else levels.getOrNull(task.level - 1)?.toDouble() ?: 0.0
        val to = levels.getOrNull(task.level)?.toDouble() ?: (task.worked + task.nextLevelIn)
        val inside = if (to > from) ((task.worked - from) / (to - from)).coerceIn(0.0, 1.0) else 0.0
        return ((task.level + inside) / 3.0).toFloat().coerceIn(0f, 1f)
    }

    /** "8 min ready", "8 min ready · 4 in grayscale", "Nothing ready yet". */
    fun bank(bank: EarnBank): String {
        val total = bank.total
        if (total < 0.5) return "Nothing ready yet"
        val words = "${BudgetText.minutes(total)} ready"
        return if (bank.grayscaleMinutes >= 0.5 && bank.minutes >= 0.5) "$words · ${BudgetText.minutes(bank.grayscaleMinutes)} in grayscale"
        else if (bank.grayscaleMinutes >= 0.5) "$words in grayscale" else words
    }

    /** "Distractions open after: Morning routine, Japanese" or null when the gate is met. */
    fun gate(gate: EarnGate, dead: Boolean): String? {
        if (gate.met) return null
        if (gate.needs.isEmpty()) return if (dead) "Distractions open after one calm thing" else "Distractions open after one habit"
        return "Distractions open after: " + gate.needs.joinToString(", ")
    }

    /** The task a session is for, by id. */
    fun taskTitle(state: EarnState?, taskId: Long?): String =
        state?.tasks?.firstOrNull { it.id == taskId }?.title ?: state?.session?.takeIf { it.taskId == taskId }?.task.orEmpty()

    /** The minutes:seconds left until [end]. */
    fun clock(end: Instant?, now: Instant): String {
        if (end == null) return ""
        val seconds = Duration.between(now, end).seconds.coerceAtLeast(0)
        return String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }

    /** "12 min" for a seen item. */
    fun seen(item: SeenItem): String = "${item.name} · ${BudgetText.minutes(item.minutes)}"
}
