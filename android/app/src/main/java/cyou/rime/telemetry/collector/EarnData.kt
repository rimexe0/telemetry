package cyou.rime.telemetry.collector

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.util.UUID

// Goals, tasks, plans and the earn actions, saved on the phone first and sent
// when the server can be reached, as habit ticks and edits are
// (docs/tasks-and-pomodoro.md, API).

/** A goal: something big the owner wants. Goals serve other goals. */
data class GoalDef(val id: Long, val title: String, val serves: List<Long>, val position: Int, val archived: Boolean)

/** A task: concrete work that serves a goal, measured by time. */
data class TaskDef(
    val id: Long,
    val title: String,
    val goalId: Long?,
    /** "one_off", "repeating" or "progressing". */
    val kind: String,
    /** 0 Sunday to 6 Saturday; empty means every day (repeating tasks). */
    val weekdays: List<Int>,
    val minMinutes: Int,
    val maxMinutes: Int,
    val defaultMinutes: Int,
    val level2Minutes: Int?,
    val level3Minutes: Int?,
    val notes: String,
    val position: Int,
    val archived: Boolean,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("title", title)
        .put("goal_id", goalId ?: JSONObject.NULL)
        .put("kind", kind)
        .put("weekdays", JSONArray(weekdays))
        .put("min_minutes", minMinutes)
        .put("max_minutes", maxMinutes)
        .put("default_minutes", defaultMinutes)
        .put("level2_minutes", level2Minutes ?: JSONObject.NULL)
        .put("level3_minutes", level3Minutes ?: JSONObject.NULL)
        .put("notes", notes)
        .put("position", position)
        .put("archived", archived)

    companion object {
        const val ONE_OFF = "one_off"
        const val REPEATING = "repeating"
        const val PROGRESSING = "progressing"
    }
}

data class PlanItem(val taskId: Long, val minutes: Int)

/** A day's plan: which tasks with which targets, and whether it is a dead day. */
data class EarnPlan(val day: String, val dead: Boolean, val items: List<PlanItem>, val confirmed: Boolean, val suggested: Boolean = false) {
    fun body(confirm: Boolean): JSONObject = JSONObject()
        .put("dead", dead)
        .put("items", JSONArray().apply { items.forEach { put(JSONObject().put("task_id", it.taskId).put("minutes", it.minutes)) } })
        .put("confirm", confirm)
}

/** One session of a past day, for the evening review. */
data class ReviewSession(val kind: String, val task: String, val minutes: Double, val answer: String, val urgentBreak: Boolean)

/** GET /v1/earn/day/{day}: a day's state and its review. */
data class EarnDay(
    val state: EarnState?,
    val sessions: List<ReviewSession>,
    val habitsDone: Int?,
    val habitsTotal: Int?,
    val distractionMinutes: Double?,
    val breaksTaken: Int?,
    val breaksUrgent: Int?,
    val unanswered: List<EarnQuestion>,
    val insight: String?,
    /** Answers to the day's work sessions: yes, partly, no, unanswered. */
    val answers: Map<String, Int> = emptyMap(),
    /** Tomorrow's plan: saved, or the system's suggestion. */
    val tomorrow: EarnPlan? = null,
)

object EarnJson {
    fun goals(json: String): List<GoalDef>? = runCatching {
        array(json, "goals").let { Earn.objects(it) }.map { item ->
            GoalDef(item.getLong("id"), item.optString("title"), longs(item.optJSONArray("serves")), item.optInt("position"), archived(item))
        }
    }.getOrNull()

    fun tasks(json: String): List<TaskDef>? = runCatching { Earn.objects(array(json, "tasks")).map(::task) }.getOrNull()

    fun task(item: JSONObject): TaskDef = TaskDef(
        id = item.getLong("id"),
        title = item.optString("title"),
        goalId = if (item.has("goal_id") && !item.isNull("goal_id")) item.optLong("goal_id") else null,
        kind = item.optString("kind").ifBlank { TaskDef.REPEATING },
        weekdays = item.optJSONArray("weekdays")?.let { days -> (0 until days.length()).map { days.optInt(it) % 7 } }.orEmpty(),
        minMinutes = item.optInt("min_minutes"),
        maxMinutes = item.optInt("max_minutes"),
        defaultMinutes = item.optInt("default_minutes"),
        level2Minutes = optInt(item, "level2_minutes"),
        level3Minutes = optInt(item, "level3_minutes"),
        notes = item.optString("notes"),
        position = item.optInt("position"),
        archived = archived(item),
    )

    /** A plan answer: the plan itself, or `{"plan": …}`. */
    fun plan(json: String, day: String): EarnPlan? = runCatching {
        val root = JSONObject(json)
        val plan = root.optJSONObject("plan") ?: root
        EarnPlan(
            day = plan.optString("day").ifBlank { day },
            dead = plan.optBoolean("dead"),
            items = Earn.objects(plan.optJSONArray("items")).map { PlanItem(it.optLong("task_id"), it.optInt("minutes")) },
            confirmed = plan.optBoolean("confirmed") || root.optBoolean("confirmed") ||
                (plan.has("confirmed_at") && !plan.isNull("confirmed_at") && plan.optString("confirmed_at").isNotBlank()),
            suggested = plan.optBoolean("suggested") || root.optBoolean("suggested") || plan.optBoolean("default"),
        )
    }.getOrNull()

    /** A day answer: the state (top level, `state` or `earn`) and its review (top level or `review`). */
    fun day(json: String): EarnDay? = runCatching {
        val root = JSONObject(json)
        val stateJson = root.optJSONObject("state") ?: root.optJSONObject("earn") ?: root.takeIf { it.has("tasks") }
        val review = root.optJSONObject("review") ?: root
        val habits = review.opt("habits")
        val breaks = review.opt("breaks")
        val habitList = habits as? JSONArray
        val answers = review.optJSONObject("answers")
        EarnDay(
            state = stateJson?.let(Earn::fromObject),
            sessions = Earn.objects(review.optJSONArray("sessions")).map {
                val minutes = it.optDouble("minutes", Double.NaN).takeIf { m -> m.isFinite() }
                    ?: run {
                        val from = Earn.instant(it, "started_at")
                        val to = Earn.instant(it, "ended_at") ?: Earn.instant(it, "work_end")
                        if (from != null && to != null) Duration.between(from, to).seconds / 60.0 else 0.0
                    }
                ReviewSession(it.optString("kind"), it.optString("task").ifBlank { it.optString("task_title") }, minutes,
                    it.optString("answer"), it.optBoolean("urgent") || it.optBoolean("break_urgent") || (it.has("urgent_at") && !it.isNull("urgent_at")))
            },
            habitsDone = habitList?.let { list -> Earn.objects(list).count { it.optBoolean("done") } } ?: (habits as? JSONObject)?.optInt("done") ?: optInt(review, "habits_done"),
            habitsTotal = habitList?.length() ?: (habits as? JSONObject)?.optInt("total") ?: optInt(review, "habits_total"),
            distractionMinutes = review.optDouble("distraction_minutes", Double.NaN).takeIf { it.isFinite() },
            breaksTaken = (breaks as? JSONObject)?.optInt("taken") ?: optInt(review, "breaks_taken"),
            breaksUrgent = (breaks as? JSONObject)?.optInt("urgent") ?: optInt(review, "urgent_breaks") ?: optInt(review, "breaks_urgent"),
            unanswered = Earn.objects(review.optJSONArray("unanswered")).map(Earn::question),
            insight = (review.opt("insight") as? String ?: (review.opt("insight") as? JSONObject)?.optString("text"))?.takeIf { it.isNotBlank() },
            answers = answers?.keys()?.asSequence()?.associateWith { answers.optInt(it) }.orEmpty(),
            tomorrow = review.optJSONObject("tomorrow")?.let { plan(it.toString(), it.optString("day")) },
        )
    }.getOrNull()

    private fun array(json: String, key: String): JSONArray {
        val trimmed = json.trim()
        return if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed).optJSONArray(key) ?: JSONArray()
    }

    private fun archived(item: JSONObject): Boolean =
        item.optBoolean("archived") || (item.has("archived_at") && !item.isNull("archived_at") && item.optString("archived_at").isNotBlank())

    private fun longs(array: JSONArray?): List<Long> = if (array == null) emptyList() else (0 until array.length()).map { array.optLong(it) }

    private fun optInt(item: JSONObject, key: String): Int? = if (item.has(key) && !item.isNull(key)) item.optInt(key) else null
}

/** An earn change made on the phone, waiting to reach the server. */
data class EarnAction(
    /** Tells two otherwise equal entries apart, so only the one sent is dropped. */
    val key: String,
    val kind: String,
    val method: String,
    /** May name a negative id: a goal or task added on the phone, sent with the server's id. */
    val path: String,
    val body: String?,
    /** When it was tapped. */
    val at: Instant,
    /** The temporary (negative) id this entry creates, for [GOAL_ADD] and [TASK_ADD]. */
    val creates: Long = 0,
    /** The session it is about: a stop or an answer; -1 for a session started on the phone. */
    val sessionId: Long = 0,
    val taskId: Long = 0,
) {
    val bodyJson: JSONObject? get() = body?.let { runCatching { JSONObject(it) }.getOrNull() }

    companion object {
        const val START = "start"
        const val STOP = "stop"
        const val ANSWER = "answer"
        const val DONE = "done"
        const val UNDONE = "undone"
        const val URGENT = "urgent"
        const val RECOVERY = "recovery"
        const val PLAN = "plan"
        const val GOAL_ADD = "goal_add"
        const val GOAL_CHANGE = "goal_change"
        const val TASK_ADD = "task_add"
        const val TASK_CHANGE = "task_change"
    }
}

/** How sending one earn action went. */
sealed interface EarnSend {
    data class Sent(val body: JSONObject?) : EarnSend
    data class Refused(val message: String) : EarnSend
    data object Retry : EarnSend
}

/**
 * Earn actions saved on the phone first and sent in the order they were
 * made: an entry is dropped once the server took it or refused it for good,
 * and one that has to wait keeps itself and every entry after it. A goal or
 * task added on the phone has a negative id until the server gives it its
 * own; later entries naming it are sent with the server's.
 */
class EarnQueue(private val store: TickStore) {
    data class Flushed(val sent: Int, val refusals: List<String>, val waiting: Int, val lastBody: JSONObject?)

    private data class State(val entries: List<EarnAction>, val resolved: Map<Long, Long>)

    private val sending = Any()

    @Synchronized
    fun entries(): List<EarnAction> = load().entries

    @Synchronized
    fun add(action: EarnAction): EarnAction {
        val state = load()
        save(State(state.entries + action, state.resolved))
        return action
    }

    /** The next temporary id for something added on the phone. */
    @Synchronized
    fun nextTemporaryId(): Long {
        val state = load()
        val used = state.entries.map { it.creates } + state.resolved.keys
        return (used.minOrNull()?.coerceAtMost(0) ?: 0) - 1
    }

    /** The server's id for a temporary one, once it gave one. */
    @Synchronized
    fun resolved(id: Long): Long = if (id < 0) load().resolved[id] ?: id else id

    fun flush(send: (EarnAction) -> EarnSend): Flushed = synchronized(sending) {
        var sent = 0
        var last: JSONObject? = null
        val refusals = mutableListOf<String>()
        for (entry in entries()) {
            val ready = resolve(entry)
            // A change to something added on the phone that the server never took: it can't go.
            if (ready == null) {
                drop(entry.key)
                continue
            }
            when (val result = send(ready)) {
                EarnSend.Retry -> break
                is EarnSend.Sent -> {
                    sent++
                    last = result.body ?: last
                    val id = result.body?.let(::createdId)
                    if (entry.creates < 0 && id != null) markResolved(entry.creates, id)
                }
                is EarnSend.Refused -> refusals += result.message
            }
            drop(entry.key)
        }
        Flushed(sent, refusals, entries().size, last)
    }

    /** The entry with the server's ids in its path and body; null when it names one that will never come. */
    @Synchronized
    fun resolve(entry: EarnAction): EarnAction? {
        val state = load()
        val pending = state.entries.map { it.creates }.filter { it < 0 }.toSet()
        fun id(value: Long): Long? = when {
            value >= 0 -> value
            state.resolved[value] != null -> state.resolved[value]
            value in pending && value != entry.creates -> null
            else -> value
        }
        var path = entry.path
        // Only goals and tasks get temporary ids; a session started offline is -1 until the start is sent.
        Regex("/(goals|tasks)/(-\\d+)(?=/|$)").findAll(entry.path).forEach { match ->
            val temporary = match.groupValues[2].toLong()
            val real = id(temporary) ?: return null
            if (real < 0) return null
            path = path.replace("/${match.groupValues[1]}/$temporary", "/${match.groupValues[1]}/$real")
        }
        val body = entry.bodyJson?.let { json ->
            for (key in listOf("task_id", "goal_id")) {
                if (json.has(key) && !json.isNull(key)) {
                    val value = json.optLong(key)
                    if (value < 0) json.put(key, id(value)?.takeIf { it >= 0 } ?: return null)
                }
            }
            json.optJSONArray("serves")?.let { serves ->
                val fixed = JSONArray()
                for (index in 0 until serves.length()) {
                    val value = serves.optLong(index)
                    id(value)?.takeIf { it >= 0 }?.let(fixed::put)
                }
                json.put("serves", fixed)
            }
            json.optJSONArray("items")?.let { items ->
                val fixed = JSONArray()
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: continue
                    val value = item.optLong("task_id")
                    val real = id(value)?.takeIf { it >= 0 } ?: continue
                    fixed.put(JSONObject(item.toString()).put("task_id", real))
                }
                json.put("items", fixed)
            }
            json.toString()
        } ?: entry.body
        return entry.copy(path = path, body = body)
    }

    @Synchronized
    private fun drop(key: String) {
        val state = load()
        save(State(state.entries.filter { it.key != key }, state.resolved))
    }

    @Synchronized
    private fun markResolved(temporary: Long, id: Long) {
        val state = load()
        save(State(state.entries, state.resolved + (temporary to id)))
    }

    private fun load(): State = decode(store.load())

    private fun save(state: State) = store.save(encode(state.entries, state.resolved))

    companion object {
        fun outcome(answer: DeviceApi.Answer?): EarnSend = when {
            answer == null -> EarnSend.Retry
            answer.status in 200..299 -> EarnSend.Sent(runCatching { JSONObject(answer.body) }.getOrNull())
            // Sending again can't change these: a break running, a gate not met, a task that is not there.
            answer.status == 400 || answer.status == 404 || answer.status == 409 || answer.status == 422 ->
                EarnSend.Refused(RawAnswer.refusalMessage(answer.status, answer.body))
            else -> EarnSend.Retry
        }

        /** The id the server gave something new: `id`, or the `id` of its `goal`, `task` or `session`. */
        fun createdId(body: JSONObject): Long? {
            if (body.has("id") && !body.isNull("id")) return body.optLong("id")
            for (key in listOf("goal", "task", "session")) {
                body.optJSONObject(key)?.let { if (it.has("id")) return it.optLong("id") }
            }
            return null
        }

        fun action(kind: String, method: String, path: String, body: JSONObject?, at: Instant, creates: Long = 0, sessionId: Long = 0, taskId: Long = 0) =
            EarnAction(UUID.randomUUID().toString(), kind, method, path, body?.toString(), at, creates, sessionId, taskId)

        private fun encode(entries: List<EarnAction>, resolved: Map<Long, Long>): String = JSONObject()
            .put("entries", JSONArray().apply {
                for (entry in entries) put(JSONObject()
                    .put("key", entry.key).put("kind", entry.kind).put("method", entry.method).put("path", entry.path)
                    .put("body", entry.body ?: JSONObject.NULL).put("at", entry.at.toString())
                    .put("creates", entry.creates).put("session_id", entry.sessionId).put("task_id", entry.taskId))
            })
            .put("resolved", JSONObject().apply { for ((from, to) in resolved) put(from.toString(), to) })
            .toString()

        private fun decode(json: String?): State {
            val root = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return State(emptyList(), emptyMap())
            val entries = Earn.objects(root.optJSONArray("entries")).mapNotNull { item ->
                runCatching {
                    EarnAction(
                        key = item.getString("key"), kind = item.getString("kind"), method = item.getString("method"), path = item.getString("path"),
                        body = if (item.isNull("body")) null else item.optString("body"), at = Instant.parse(item.getString("at")),
                        creates = item.optLong("creates"), sessionId = item.optLong("session_id"), taskId = item.optLong("task_id"),
                    )
                }.getOrNull()
            }
            val resolvedJson = root.optJSONObject("resolved")
            val resolved = resolvedJson?.keys()?.asSequence()?.mapNotNull { key -> key.toLongOrNull()?.let { it to resolvedJson.optLong(key) } }?.toMap().orEmpty()
            return State(entries, resolved)
        }
    }
}

/**
 * What the phone shows before the server answers: the saved state with the
 * waiting actions on top, and each session's phase worked out from its times,
 * so a pomodoro started offline runs, winds down and rests on time.
 */
object EarnLocal {
    /** A session started on the phone that the server has not taken yet. */
    const val LOCAL_SESSION = -1L

    fun apply(state: EarnState?, actions: List<EarnAction>, now: Instant): EarnState? {
        if (state == null) return null
        var result = state
        for (action in actions) result = applyOne(result!!, action)
        val session = result!!.session?.let { phaseAt(it, now, result.settings) }
        return result.copy(session = session)
    }

    private fun applyOne(state: EarnState, action: EarnAction): EarnState {
        val body = action.bodyJson
        return when (action.kind) {
            EarnAction.START -> {
                val running = state.session?.let { phaseAt(it, action.at, state.settings) }
                if (running != null) return state
                val kind = body?.optString("kind").orEmpty().ifBlank { "work" }
                val taskId = body?.takeIf { it.has("task_id") && !it.isNull("task_id") }?.optLong("task_id")
                state.copy(session = localSession(state, kind, taskId, action.at))
            }
            EarnAction.STOP -> {
                val session = state.session ?: return state
                if (action.sessionId != session.id && !(session.local && action.sessionId == LOCAL_SESSION)) return state
                val breakMinutes = breakMinutes(state.settings, session)
                val stopped = session.copy(workEnd = action.at, windDownAt = action.at, phase = "break", phaseEnd = action.at.plusSeconds(breakMinutes * 60L),
                    breakEnd = action.at.plusSeconds(breakMinutes * 60L))
                val done = body?.optBoolean("done") == true
                state.copy(session = stopped, tasks = if (done) markDone(state.tasks, session.taskId, true) else state.tasks)
            }
            EarnAction.ANSWER -> if (state.question?.sessionId == action.sessionId) state.copy(question = null) else state
            EarnAction.DONE -> state.copy(tasks = markDone(state.tasks, action.taskId, true))
            EarnAction.UNDONE -> state.copy(tasks = markDone(state.tasks, action.taskId, false))
            EarnAction.URGENT -> state.session?.takeIf { phaseAt(it, action.at, state.settings)?.resting == true }
                ?.let { state.copy(session = null) } ?: state
            // Today's plan saved on the phone: confirmed at once.
            EarnAction.PLAN -> if (action.path.endsWith("/${state.day}")) state.copy(confirmed = body?.optBoolean("confirm") == true || state.confirmed,
                dead = body?.optBoolean("dead") ?: state.dead) else state
            EarnAction.RECOVERY -> {
                val item = body?.optString("item").orEmpty()
                state.copy(recovery = state.recovery.map { if (it.item == item) it.copy(done = true) else it })
            }
            else -> state
        }
    }

    private fun markDone(tasks: List<EarnTask>, taskId: Long?, done: Boolean): List<EarnTask> =
        tasks.map { if (it.id == taskId) it.copy(done = done, level = if (done) 3 else it.level, nextLevelIn = if (done) 0.0 else it.nextLevelIn) else it }

    private fun breakMinutes(settings: EarnSettings, session: EarnSession): Int = when {
        session.kind != "work" -> settings.freeBreakMinutes
        session.longBreak -> settings.longBreakMinutes
        else -> settings.breakMinutes
    }

    /** A session as the server would start it, from what the phone knows. */
    fun localSession(state: EarnState, kind: String, taskId: Long?, at: Instant): EarnSession {
        val settings = state.settings
        val task = state.tasks.firstOrNull { it.id == taskId }
        val half = kind == "work" && task != null && !task.started
        val length = when (kind) {
            "work" -> if (half) settings.workMinutes / 2.0 else settings.workMinutes.toDouble()
            "window" -> minOf(state.bank.total, settings.windowMinutes.toDouble())
            else -> settings.freeMinutes.toDouble()
        }
        val workEnd = at.plusSeconds((length * 60).toLong())
        val session = EarnSession(LOCAL_SESSION, kind, taskId, if (kind == "work") "work" else "open", at, workEnd, null, half, workEnd, 0, false,
            grayscale = kind == "window" && (state.dead || state.bank.minutes < length), local = true)
        return session.copy(breakEnd = workEnd.plusSeconds(breakMinutes(settings, session) * 60L))
    }

    /** The session's phase at [now] from its times; null once its break is over. */
    fun phaseAt(session: EarnSession, now: Instant, settings: EarnSettings): EarnSession? {
        val workEnd = session.workEnd ?: return session
        val breakEnd = session.breakEnd ?: workEnd.plusSeconds(breakMinutes(settings, session) * 60L)
        return when {
            !now.isBefore(breakEnd) -> null
            !now.isBefore(workEnd) -> session.copy(phase = "break", phaseEnd = breakEnd, breakEnd = breakEnd)
            session.kind != "work" -> session.copy(phase = "open", phaseEnd = workEnd, breakEnd = breakEnd)
            // A stopped session already says break.
            session.phase == "break" -> session.copy(phaseEnd = breakEnd, breakEnd = breakEnd)
            !now.isBefore(windDownStart(session, workEnd, settings)) -> session.copy(phase = "wind_down", phaseEnd = workEnd, breakEnd = breakEnd)
            else -> session.copy(phase = "work", phaseEnd = windDownStart(session, workEnd, settings), breakEnd = breakEnd)
        }
    }

    /**
     * When the wind-down starts: the server's time, else the last wind-down
     * minutes of a full pomodoro. A half pomodoro has none (it may silently
     * become a full one), as the server counts it.
     */
    fun windDownStart(session: EarnSession, workEnd: Instant, settings: EarnSettings): Instant {
        session.windDownAt?.let { if (!it.isAfter(workEnd)) return it }
        if (session.kind != "work" || session.half) return workEnd
        return workEnd.minusSeconds(settings.windDownMinutes * 60L)
    }

    /** The tasks in a state, standing in for the task list until it was fetched once. */
    fun tasksFromState(state: EarnState?): List<TaskDef>? = state?.tasks?.mapIndexed { index, task ->
        TaskDef(task.id, task.title, task.goalId, task.kind.ifBlank { TaskDef.REPEATING }, emptyList(), task.min, task.max.coerceAtLeast(task.target),
            task.target, null, null, "", index, false)
    }

    /** Goals with the waiting changes on top. */
    fun goals(list: List<GoalDef>?, actions: List<EarnAction>): List<GoalDef>? {
        val relevant = actions.filter { it.kind == EarnAction.GOAL_ADD || it.kind == EarnAction.GOAL_CHANGE }
        if (relevant.isEmpty()) return list
        val goals = list.orEmpty().toMutableList()
        for (action in relevant) {
            val body = action.bodyJson ?: continue
            if (action.kind == EarnAction.GOAL_ADD) {
                goals += GoalDef(action.creates, body.optString("title"), longs(body.optJSONArray("serves")), goals.size, false)
            } else {
                val id = action.path.substringAfterLast('/').toLongOrNull() ?: continue
                val index = goals.indexOfFirst { it.id == id }
                if (index < 0) continue
                val goal = goals[index]
                goals[index] = goal.copy(
                    title = if (body.has("title")) body.optString("title") else goal.title,
                    serves = body.optJSONArray("serves")?.let(::longs) ?: goal.serves,
                    archived = if (body.has("archived")) body.optBoolean("archived") else goal.archived,
                )
            }
        }
        return goals
    }

    /** Tasks with the waiting changes on top. */
    fun tasks(list: List<TaskDef>?, actions: List<EarnAction>): List<TaskDef>? {
        val relevant = actions.filter { it.kind == EarnAction.TASK_ADD || it.kind == EarnAction.TASK_CHANGE }
        if (relevant.isEmpty()) return list
        val tasks = list.orEmpty().toMutableList()
        for (action in relevant) {
            val body = action.bodyJson ?: continue
            if (action.kind == EarnAction.TASK_ADD) {
                tasks += EarnJson.task(JSONObject(body.toString()).put("id", action.creates))
            } else {
                val id = action.path.substringAfterLast('/').toLongOrNull() ?: continue
                val index = tasks.indexOfFirst { it.id == id }
                if (index < 0) continue
                val merged = tasks[index].toJson()
                for (key in body.keys()) merged.put(key, body.get(key))
                tasks[index] = EarnJson.task(merged.put("id", id))
            }
        }
        return tasks
    }

    /** The newest waiting plan for [day], if one is waiting to be sent. */
    fun plan(day: String, actions: List<EarnAction>): EarnPlan? = actions.lastOrNull { it.kind == EarnAction.PLAN && it.path.endsWith("/$day") }?.let { action ->
        val body = action.bodyJson ?: return@let null
        EarnPlan(day, body.optBoolean("dead"), Earn.objects(body.optJSONArray("items")).map { PlanItem(it.optLong("task_id"), it.optInt("minutes")) },
            confirmed = body.optBoolean("confirm"))
    }

    private fun longs(array: JSONArray): List<Long> = (0 until array.length()).map { array.optLong(it) }
}

/** The saved answers for goals, tasks, plans and days, each read again only when changed. */
object EarnCache {
    private const val PREFS = "telemetry-earn"
    const val GOALS = "goals"
    const val TASKS = "tasks"

    fun read(context: Context, key: String): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null)

    fun store(context: Context, key: String, body: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key, body).putString("$key:at", Instant.now().toString()).commit()
    }

    fun planKey(day: String) = "plan:$day"
    fun dayKey(day: String) = "day:$day"

    /** Fetches and keeps one answer if it reads; false when the server did not give it. Blocking IO. */
    fun refresh(context: Context, key: String, path: String, readable: (String) -> Boolean): Boolean {
        val answer = DeviceApi.send(context, "GET", path) ?: return false
        if (answer.status != 200 || !readable(answer.body)) return false
        store(context, key, answer.body)
        return true
    }

    fun goals(context: Context): List<GoalDef>? = read(context, GOALS)?.let(EarnJson::goals)
    fun tasks(context: Context): List<TaskDef>? = read(context, TASKS)?.let(EarnJson::tasks)
    fun plan(context: Context, day: String): EarnPlan? = read(context, planKey(day))?.let { EarnJson.plan(it, day) }
    fun day(context: Context, day: String): EarnDay? = read(context, dayKey(day))?.let(EarnJson::day)

    /** Old plans and days are dropped from the phone once a week has passed; the server keeps them. */
    fun prune(context: Context, keepFrom: String) {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = preferences.all.keys.filter { (it.startsWith("plan:") || it.startsWith("day:")) && it.substringAfter(':').substringBefore(':') < keepFrom }
        if (old.isNotEmpty()) preferences.edit().apply { old.forEach { remove(it) } }.apply()
    }
}

/**
 * The phone's earn actions: recorded at once (on the screen through
 * [EarnLocal]) and sent when the server can be reached, by the app and every
 * collection cycle ([PolicyWatch]).
 */
object EarnActions {
    private const val PREFS = "telemetry-earn-queue"
    private const val KEY_QUEUE = "queue"
    private const val KEY_NOTICE = "notice"
    /** A start sent later than this is moved back to when it was tapped. */
    private val LATE: Duration = Duration.ofMinutes(1)
    private val MOST_BACK: Duration = Duration.ofMinutes(60)

    @Volatile private var queue: EarnQueue? = null

    fun queue(context: Context): EarnQueue = queue ?: synchronized(this) {
        queue ?: EarnQueue(object : TickStore {
            private val preferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            override fun load(): String? = preferences.getString(KEY_QUEUE, null)
            override fun save(json: String) {
                preferences.edit().putString(KEY_QUEUE, json).commit()
                HabitWidgets.changed(context)
            }
        }).also { queue = it }
    }

    private fun record(context: Context, kind: String, method: String, path: String, body: JSONObject?, at: Instant = Instant.now(),
                       creates: Long = 0, sessionId: Long = 0, taskId: Long = 0): EarnAction {
        // A new start: what is stopped or answered for "the session started offline" is this one.
        if (kind == EarnAction.START) context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("started").commit()
        val action = queue(context).add(EarnQueue.action(kind, method, path, body, at, creates, sessionId, taskId))
        EarnRuntime.changed(context)
        return action
    }

    fun startWork(context: Context, taskId: Long) =
        record(context, EarnAction.START, "POST", "/v1/earn/sessions", JSONObject().put("kind", "work").put("task_id", taskId), taskId = taskId)

    /** Opens distractions from the bank. */
    fun startWindow(context: Context) = record(context, EarnAction.START, "POST", "/v1/earn/sessions", JSONObject().put("kind", "window"))

    fun startFree(context: Context) = record(context, EarnAction.START, "POST", "/v1/earn/sessions", JSONObject().put("kind", "free"))

    /** Ends the session; with [done] the task is done for the day. Its break starts now. */
    fun stop(context: Context, sessionId: Long, done: Boolean) =
        record(context, EarnAction.STOP, "POST", "/v1/earn/sessions/$sessionId/stop", JSONObject().put("done", done), sessionId = sessionId)

    fun answer(context: Context, sessionId: Long, answer: String, note: String = "") =
        record(context, EarnAction.ANSWER, "POST", "/v1/earn/sessions/$sessionId/answer",
            JSONObject().put("answer", answer).apply { if (note.isNotBlank()) put("note", note) }, sessionId = sessionId)

    fun taskDone(context: Context, taskId: Long, day: String, done: Boolean) =
        record(context, if (done) EarnAction.DONE else EarnAction.UNDONE, "POST", "/v1/tasks/$taskId/${if (done) "done" else "undone"}",
            JSONObject().put("day", day), taskId = taskId)

    fun urgent(context: Context) = record(context, EarnAction.URGENT, "POST", "/v1/earn/break/urgent", JSONObject())

    fun recovery(context: Context, item: String) = record(context, EarnAction.RECOVERY, "POST", "/v1/earn/recovery", JSONObject().put("item", item))

    fun plan(context: Context, plan: EarnPlan, confirm: Boolean) =
        record(context, EarnAction.PLAN, "PUT", "/v1/earn/plan/${plan.day}", plan.body(confirm))

    fun addGoal(context: Context, title: String, serves: List<Long> = emptyList()): Long {
        val id = queue(context).nextTemporaryId()
        record(context, EarnAction.GOAL_ADD, "POST", "/v1/goals", JSONObject().put("title", title).put("serves", JSONArray(serves)), creates = id)
        return id
    }

    fun changeGoal(context: Context, id: Long, change: JSONObject) = record(context, EarnAction.GOAL_CHANGE, "PATCH", "/v1/goals/$id", change)

    fun addTask(context: Context, task: TaskDef): Long {
        val id = queue(context).nextTemporaryId()
        record(context, EarnAction.TASK_ADD, "POST", "/v1/tasks", task.toJson(), creates = id)
        return id
    }

    fun changeTask(context: Context, id: Long, change: JSONObject) = record(context, EarnAction.TASK_CHANGE, "PATCH", "/v1/tasks/$id", change)

    /**
     * Sends what is waiting, in order. A start sent late is moved back to when
     * it was tapped (at most an hour). A refusal's message is kept to be
     * shown once. Blocking IO.
     */
    fun flush(context: Context): EarnQueue.Flushed {
        val flushed = queue(context).flush { action ->
            // A stop or answer for a session started offline goes to the server's id for it.
            val path = if (action.sessionId == EarnLocal.LOCAL_SESSION) {
                // The start was refused, so there is no session to stop or answer.
                val id = startedId(context) ?: return@flush EarnSend.Refused("The session never started on the server.")
                action.path.replace("/sessions/${EarnLocal.LOCAL_SESSION}/", "/sessions/$id/")
            } else action.path
            val outcome = EarnQueue.outcome(DeviceApi.send(context, action.method, path, action.body))
            if (action.kind == EarnAction.START && outcome is EarnSend.Sent) {
                val id = outcome.body?.let(EarnQueue::createdId)
                if (id != null) {
                    keepStarted(context, id)
                    val late = Duration.between(action.at, Instant.now())
                    if (late > LATE) {
                        val back = maxOf(action.at, Instant.now().minus(MOST_BACK))
                        DeviceApi.send(context, "POST", "/v1/earn/sessions/$id/backdate", JSONObject().put("started_at", back.toString()).toString())
                    }
                }
            }
            outcome
        }
        flushed.refusals.lastOrNull()?.let { message ->
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_NOTICE, message).apply()
        }
        flushed.lastBody?.let { body -> stateIn(body)?.let { NowCache.patchEarn(context, it) } }
        return flushed
    }

    /** The earn state in an answer: `earn`, `state`, or the answer itself when it is one. */
    fun stateIn(body: JSONObject): JSONObject? =
        body.optJSONObject("earn") ?: body.optJSONObject("state") ?: body.takeIf { it.has("enabled") && it.has("tasks") }

    private fun keepStarted(context: Context, id: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("started", id).commit()

    private fun startedId(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("started", 0L).takeIf { it > 0 }

    fun takeNotice(context: Context): String? {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val message = preferences.getString(KEY_NOTICE, null) ?: return null
        preferences.edit().remove(KEY_NOTICE).apply()
        return message
    }

    /** Fresh goals, tasks, today's and tomorrow's plans. Blocking IO. */
    fun refresh(context: Context, today: String?, tomorrow: String?) {
        EarnCache.refresh(context, EarnCache.GOALS, "/v1/goals") { EarnJson.goals(it) != null }
        EarnCache.refresh(context, EarnCache.TASKS, "/v1/tasks") { EarnJson.tasks(it) != null }
        for (day in listOfNotNull(today, tomorrow)) {
            EarnCache.refresh(context, EarnCache.planKey(day), "/v1/earn/plan/$day") { EarnJson.plan(it, day) != null }
        }
    }

    fun refreshDay(context: Context, day: String): Boolean =
        EarnCache.refresh(context, EarnCache.dayKey(day), "/v1/earn/day/$day") { EarnJson.day(it) != null }
}
