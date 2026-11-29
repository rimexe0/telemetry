package cyou.rime.telemetry.collector

import org.json.JSONArray
import org.json.JSONObject

/** The welcome and setup's screens, in order (owner 2026-11-29, build/design/setup-mockups.html). */
enum class SetupScreen(val title: String, val numbered: Boolean = true) {
    CONNECT("Connect"),
    PERMISSIONS("Permissions"),
    GOALS("Goals"),
    TASKS("Tasks"),
    HABITS("Your habits"),
    EARNING("Distractions"),
    READY("Ready", numbered = false);

    /** "Setup · 2 of 6", or empty for Ready. */
    val step: String get() = if (numbered) "Setup · ${ordinal + 1} of ${entries.count { it.numbered }}" else ""

    fun next(): SetupScreen? = entries.getOrNull(ordinal + 1)
    fun previous(): SetupScreen? = entries.getOrNull(ordinal - 1)

    companion object {
        fun of(name: String?): SetupScreen? = entries.firstOrNull { it.name == name }

        /** Where an old step (the app's "Setup needs attention", the panel's links) is set up now. */
        fun of(step: SetupStep): SetupScreen = if (step == SetupStep.PAIR) CONNECT else PERMISSIONS
    }
}

/** What a permission row unlocks, as setup groups them. */
enum class PermissionGroup(val title: String) {
    NEEDED("Needed"),
    BREAKS("Breaks and focus"),
    EXTRAS("Extras"),
}

/** One permission row: a short name, the one line of why, and its group. */
data class PermissionRow(val step: SetupStep?, val key: String, val label: String, val why: String, val group: PermissionGroup)

object SetupPermissions {
    /** The bubble's row; it is not one of the old steps. */
    const val BUBBLE = "bubble"

    val rows: List<PermissionRow> = listOf(
        PermissionRow(SetupStep.USAGE_ACCESS, "usage", "See which app is open", "So Telemetry can tell work from scrolling.", PermissionGroup.NEEDED),
        PermissionRow(SetupStep.BLOCKING, "blocking", "Close distracting apps", "Blocking hides them during work and breaks and says why.", PermissionGroup.NEEDED),
        PermissionRow(SetupStep.BATTERY, "battery", "Run in the background", "Stops Android from pausing collection to save battery.", PermissionGroup.NEEDED),
        PermissionRow(SetupStep.START, "start", "Collect on this phone", "Starts collection now; a small notification shows while it runs.", PermissionGroup.NEEDED),
        PermissionRow(SetupStep.BREAK_OVERLAY, "overlay", "Break screen over apps", "Breaks cover the screen with a calm sky, also with blocking off.", PermissionGroup.BREAKS),
        PermissionRow(SetupStep.FOCUS_ACCESS, "focus", "Quiet mode in pomodoros", "Turns on Telemetry's own focus mode while you work.", PermissionGroup.BREAKS),
        PermissionRow(SetupStep.NOTIFICATION_ACCESS, "listener", "Hide blocked apps' alerts", "Removes notifications from apps that are blocked right now.", PermissionGroup.BREAKS),
        PermissionRow(null, BUBBLE, "Open as a bubble", "Today and the running pomodoro over other apps.", PermissionGroup.BREAKS),
        PermissionRow(SetupStep.NOTIFICATIONS, "notifications", "Notifications", "Reminders and sync notices; you pick which kinds in Settings.", PermissionGroup.EXTRAS),
        PermissionRow(SetupStep.LOCATION, "location", "Location", "Notices when you've gone outside.", PermissionGroup.EXTRAS),
        PermissionRow(SetupStep.BACKGROUND_LOCATION, "background_location", "Location all the time", "Notices going outside while the phone is in your pocket.", PermissionGroup.EXTRAS),
        PermissionRow(SetupStep.HEALTH, "health", "Health Connect", "Sleep and steps, to notice waking and moving.", PermissionGroup.EXTRAS),
        PermissionRow(SetupStep.SAMSUNG_HEALTH, "samsung", "Samsung Health", "Your watch's heart rate, walks and sleep, read-only.", PermissionGroup.EXTRAS),
        PermissionRow(SetupStep.CALENDAR, "calendar", "Calendar", "Read-only, so plans leave room for appointments.", PermissionGroup.EXTRAS),
    )

    /** The rows that must be done before Continue: the required steps. */
    fun required(done: Set<String>): Boolean = rows.filter { it.step?.required == true }.all { it.key in done }
}

/** A habit (by id), a habit group (by name) or a task (by id), as the earn settings name them. */
data class EarnItemRef(val kind: String, val id: String) {
    fun toJson(): JSONObject = JSONObject().put("kind", kind).put("id", id)

    companion object {
        const val HABIT = "habit"
        const val GROUP = "group"
        const val TASK = "task"

        fun of(json: JSONObject?): EarnItemRef? {
            json ?: return null
            val kind = json.optString("kind").trim()
            val id = json.optString("id").trim()
            return if (kind in setOf(HABIT, GROUP, TASK) && id.isNotEmpty()) EarnItemRef(kind, id) else null
        }
    }
}

/** An unlock rule: when [item] is done, [minutes] go in the bank, grayscale or not, until a time or not. */
data class EarnRuleDef(val item: EarnItemRef, val minutes: Int, val grayscale: Boolean, val until: String) {
    fun toJson(): JSONObject = JSONObject().put("item", item.toJson()).put("minutes", minutes).apply {
        if (grayscale) put("grayscale", true)
        if (until.isNotBlank()) put("until", until)
    }

    companion object {
        fun of(json: JSONObject?): EarnRuleDef? {
            json ?: return null
            val item = EarnItemRef.of(json.optJSONObject("item")) ?: return null
            return EarnRuleDef(item, json.optInt("minutes"), json.optBoolean("grayscale"), json.optString("until").trim())
        }
    }
}

/**
 * The owner's earn settings (policy config `earn`) being set up. Numbers at
 * 0 take the server's defaults, which the owner accepted (docs/tasks-and-pomodoro.md).
 * [toJson] gives exactly the config's `earn`, with nothing added that was
 * not chosen.
 */
data class EarnDraft(
    val enabled: Boolean = false,
    val workMinutes: Int = 0,
    val breakMinutes: Int = 0,
    val longBreakMinutes: Int = 0,
    val longBreakEvery: Int = 0,
    val freeMinutes: Int = 0,
    val freeBreakMinutes: Int = 0,
    val windDownMinutes: Int = 0,
    val windowMinutes: Int = 0,
    val recoveryMinutes: Int = 0,
    val required: List<EarnItemRef> = emptyList(),
    val rules: List<EarnRuleDef> = emptyList(),
    val recovery: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().put("enabled", enabled).apply {
        for ((key, value) in numbers()) if (value > 0) put(key, value)
        if (required.isNotEmpty()) put("required", JSONArray(required.map { it.toJson() }))
        if (rules.isNotEmpty()) put("rules", JSONArray(rules.map { it.toJson() }))
        if (recovery.isNotEmpty()) put("recovery", JSONArray(recovery))
    }

    fun numbers(): List<Pair<String, Int>> = listOf(
        "work_minutes" to workMinutes, "break_minutes" to breakMinutes, "long_break_minutes" to longBreakMinutes,
        "long_break_every" to longBreakEvery, "free_minutes" to freeMinutes, "free_break_minutes" to freeBreakMinutes,
        "wind_down_minutes" to windDownMinutes, "window_minutes" to windowMinutes, "recovery_minutes" to recoveryMinutes,
    )

    fun withNumber(key: String, value: Int): EarnDraft = when (key) {
        "work_minutes" -> copy(workMinutes = value)
        "break_minutes" -> copy(breakMinutes = value)
        "long_break_minutes" -> copy(longBreakMinutes = value)
        "long_break_every" -> copy(longBreakEvery = value)
        "free_minutes" -> copy(freeMinutes = value)
        "free_break_minutes" -> copy(freeBreakMinutes = value)
        "wind_down_minutes" -> copy(windDownMinutes = value)
        "window_minutes" -> copy(windowMinutes = value)
        "recovery_minutes" -> copy(recoveryMinutes = value)
        else -> this
    }

    // The setup's suggestions. Each starts off and changes only what it names.

    /** "Pomodoro 25 · break 5 · 15 after 4", set out in so many words. */
    val pomodoro: Boolean get() = workMinutes == 25 && breakMinutes == 5 && longBreakMinutes == 15 && longBreakEvery == 4

    fun withPomodoro(on: Boolean): EarnDraft =
        if (on) copy(workMinutes = 25, breakMinutes = 5, longBreakMinutes = 15, longBreakEvery = 4)
        else copy(workMinutes = 0, breakMinutes = 0, longBreakMinutes = 0, longBreakEvery = 0)

    fun groupRule(group: String): EarnRuleDef = EarnRuleDef(EarnItemRef(EarnItemRef.GROUP, group), GROUP_MINUTES, grayscale = true, until = GROUP_UNTIL)

    fun hasRule(rule: EarnRuleDef): Boolean = rule in rules

    fun withRule(rule: EarnRuleDef, on: Boolean): EarnDraft = copy(rules = if (on) (rules - rule) + rule else rules - rule)

    fun hasRequired(item: EarnItemRef): Boolean = item in required

    fun withRequired(item: EarnItemRef, on: Boolean): EarnDraft = copy(required = if (on) (required - item) + item else required - item)

    fun withCalm(item: String, on: Boolean): EarnDraft {
        val name = item.trim()
        if (name.isEmpty()) return this
        val kept = recovery.filter { !it.equals(name, ignoreCase = true) }
        return copy(recovery = if (on) kept + name else kept)
    }

    companion object {
        const val GROUP_MINUTES = 12
        const val GROUP_UNTIL = "11:00"

        /** Calm things suggested for a dead day, as chips that start off. */
        val CALM = listOf("Go outside", "Stretch", "Shower", "Eat", "Music", "Rest")

        /** The server's defaults for each number, shown where a number is left at 0. */
        val DEFAULTS = mapOf(
            "work_minutes" to 25, "break_minutes" to 5, "long_break_minutes" to 15, "long_break_every" to 4,
            "free_minutes" to 25, "free_break_minutes" to 5, "wind_down_minutes" to 2, "window_minutes" to 12, "recovery_minutes" to 6,
        )

        val LABELS = mapOf(
            "work_minutes" to "Pomodoro", "break_minutes" to "Break", "long_break_minutes" to "Long break",
            "long_break_every" to "Pomodoros before a long break", "free_minutes" to "Free stretch", "free_break_minutes" to "Break after free time",
            "wind_down_minutes" to "Wind-down", "window_minutes" to "Most one window opens", "recovery_minutes" to "A calm thing opens",
        )

        val UNITS = mapOf("long_break_every" to "")

        fun of(json: JSONObject?): EarnDraft {
            json ?: return EarnDraft()
            fun objects(key: String): List<JSONObject> = json.optJSONArray(key)?.let { array -> (0 until array.length()).mapNotNull { array.optJSONObject(it) } }.orEmpty()
            return EarnDraft(
                enabled = json.optBoolean("enabled"),
                workMinutes = json.optInt("work_minutes"),
                breakMinutes = json.optInt("break_minutes"),
                longBreakMinutes = json.optInt("long_break_minutes"),
                longBreakEvery = json.optInt("long_break_every"),
                freeMinutes = json.optInt("free_minutes"),
                freeBreakMinutes = json.optInt("free_break_minutes"),
                windDownMinutes = json.optInt("wind_down_minutes"),
                windowMinutes = json.optInt("window_minutes"),
                recoveryMinutes = json.optInt("recovery_minutes"),
                required = objects("required").mapNotNull(EarnItemRef::of),
                rules = objects("rules").mapNotNull(EarnRuleDef::of),
                recovery = json.optJSONArray("recovery")?.let { array -> (0 until array.length()).map { array.optString(it).trim() }.filter { it.isNotEmpty() } }.orEmpty(),
            )
        }
    }
}

/** The Ready screen's plain words. */
object SetupSummary {
    /** What turning earning on changes, before anything blocks. */
    val changes = listOf(
        "Distractions close now, until you earn time.",
        "The budget, door and emergency button go away.",
        "Breaks cover the screen; calls still work.",
    )

    /** "2 goals · 1 task · 1 group". */
    fun setUp(goals: Int, tasks: Int, groups: Int): String =
        listOf(count(goals, "goal"), count(tasks, "task"), count(groups, "group")).joinToString(" · ")

    private fun count(n: Int, word: String) = "$n $word${if (n == 1) "" else "s"}"

    /** What must be done before anything opens. */
    fun required(draft: EarnDraft, name: (EarnItemRef) -> String): String =
        if (draft.required.isEmpty()) "Required: any one habit" else "Required: " + draft.required.joinToString(", ", transform = name)

    fun rules(draft: EarnDraft, name: (EarnItemRef) -> String): List<String> = draft.rules.map { rule ->
        buildString {
            append("${name(rule.item)} → ${rule.minutes} min")
            if (rule.grayscale) append(" grayscale")
            if (rule.until.isNotBlank()) append(", until ${rule.until}")
        }
    }
}
