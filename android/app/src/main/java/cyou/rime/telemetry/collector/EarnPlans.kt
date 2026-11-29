package cyou.rime.telemetry.collector

import java.time.LocalDate

/**
 * The plan screen's rules (docs/tasks-and-pomodoro.md, Planning): the
 * default plan for a day with none saved, and each task's slider range. The
 * minimum is offered only on a dead day; otherwise the lowest choice is one
 * step above it.
 */
object EarnPlans {
    const val STEP = 5

    /** 0 Sunday to 6 Saturday, as the server counts weekdays. */
    fun weekday(day: String): Int? = runCatching { LocalDate.parse(day).dayOfWeek.value % 7 }.getOrNull()

    /**
     * Repeating tasks for the weekday, progressing tasks, and the one-off
     * tasks of the plan before that are not done, each at its usual minutes
     * (or the day before's target).
     */
    fun default(day: String, tasks: List<TaskDef>, before: EarnPlan?, done: Set<Long> = emptySet()): EarnPlan {
        val weekday = weekday(day)
        val earlier = before?.items?.associate { it.taskId to it.minutes }.orEmpty()
        val chosen = tasks.filter { !it.archived }.filter { task ->
            when (task.kind) {
                TaskDef.REPEATING -> task.weekdays.isEmpty() || weekday == null || weekday in task.weekdays
                TaskDef.PROGRESSING -> true
                TaskDef.ONE_OFF -> task.id in earlier && task.id !in done
                else -> false
            }
        }.sortedWith(compareBy({ it.position }, { it.id }))
        val items = chosen.map { task ->
            val usual = task.defaultMinutes.takeIf { it > 0 } ?: earlier[task.id] ?: task.maxMinutes
            PlanItem(task.id, clamp(usual, task, dead = false))
        }
        return EarnPlan(day, dead = false, items = items, confirmed = false, suggested = true)
    }

    /** What the slider offers for [task]: the minimum only on a dead day. */
    fun range(task: TaskDef, dead: Boolean): IntRange {
        val max = task.maxMinutes.coerceAtLeast(task.minMinutes).coerceAtLeast(STEP)
        val min = task.minMinutes.coerceAtLeast(0)
        val low = if (dead) min else (min + STEP).coerceAtMost(max)
        return low..max
    }

    fun clamp(minutes: Int, task: TaskDef, dead: Boolean): Int = minutes.coerceIn(range(task, dead))

    /** Switching the dead day: on puts every task at its minimum; off back to its usual minutes. */
    fun withDead(plan: EarnPlan, tasks: List<TaskDef>, dead: Boolean): EarnPlan {
        val byId = tasks.associateBy { it.id }
        return plan.copy(dead = dead, items = plan.items.map { item ->
            val task = byId[item.taskId] ?: return@map item
            item.copy(minutes = if (dead) task.minMinutes.coerceAtLeast(0) else clamp(task.defaultMinutes.takeIf { it > 0 } ?: item.minutes, task, false))
        })
    }

    /** The plan to show: the one waiting to be sent, else the saved one, else the default. */
    fun prefill(day: String, waiting: EarnPlan?, saved: EarnPlan?, tasks: List<TaskDef>, before: EarnPlan?): EarnPlan {
        val known = tasks.map { it.id }.toSet()
        val plan = waiting ?: saved?.takeIf { it.items.isNotEmpty() || it.confirmed } ?: default(day, tasks, before)
        return plan.copy(items = plan.items.filter { it.taskId in known || known.isEmpty() })
    }

    /** Snaps slider minutes to the step, kept inside the range. */
    fun snap(value: Float, range: IntRange): Int {
        val stepped = (Math.round(value / STEP) * STEP)
        return stepped.coerceIn(range.first, range.last)
    }
}
