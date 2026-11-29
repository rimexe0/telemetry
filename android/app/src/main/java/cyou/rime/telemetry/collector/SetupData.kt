package cyou.rime.telemetry.collector

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The goals, tasks and habits that setup and Settings link, as the phone
 * saved them with the changes waiting to be sent on top. Each change is
 * saved on the phone first ([EarnActions], [HabitEdits]) and sent at once
 * when the server can be reached. Nothing here is made without a tap.
 */
class SetupData(private val context: Context, private val scope: CoroutineScope) {
    var goals by mutableStateOf<List<GoalDef>>(emptyList())
        private set
    var tasks by mutableStateOf<List<TaskDef>>(emptyList())
        private set
    /** Null until the habits were ever saved on this phone. */
    var habits by mutableStateOf<List<HabitDef>?>(null)
        private set
    /** Why the last change was refused, once. */
    var notice by mutableStateOf<String?>(null)

    private var sending: Job? = null

    init {
        reload()
    }

    /** The habit groups in use, in the habits' order. */
    val groups: List<String> get() = habits.orEmpty().map { it.group }.filter { it.isNotBlank() }.distinct()

    fun reload() {
        val actions = EarnActions.queue(context).entries()
        goals = EarnLocal.goals(EarnCache.goals(context), actions).orEmpty().filter { !it.archived }
        tasks = EarnLocal.tasks(EarnCache.tasks(context) ?: EarnLocal.tasksFromState(Earn.parse(NowCache.read(context)?.json)), actions).orEmpty()
            .filter { !it.archived }.sortedWith(compareBy({ it.position }, { it.id }))
        habits = EditQueue.apply(HabitCache.list(context), HabitEdits.queue(context).entries())?.active
    }

    /** Sends what waits and fetches the lists again. */
    fun refresh() {
        if (sending?.isActive == true) return
        sending = scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { EarnActions.flush(context) }
                runCatching { HabitEdits.flush(context) }
                runCatching { EarnActions.refresh(context, null, null) }
                runCatching { HabitCache.refresh(context, HabitCache.LIST) }
            }
            EarnActions.takeNotice(context)?.let { notice = it }
            HabitEdits.takeNotice(context)?.let { notice = it }
            reload()
        }
    }

    private fun changed() {
        reload()
        sending?.cancel()
        sending = null
        refresh()
    }

    fun addGoal(title: String) {
        val name = title.trim()
        if (name.isEmpty()) return
        EarnActions.addGoal(context, name)
        changed()
    }

    /** The goals [goal] serves. */
    fun setServes(goal: Long, serves: List<Long>) {
        EarnActions.changeGoal(context, goal, JSONObject().put("serves", JSONArray(serves)))
        changed()
    }

    fun removeGoal(goal: Long) {
        EarnActions.changeGoal(context, goal, JSONObject().put("archived", true))
        changed()
    }

    fun addTask(task: TaskDef) {
        if (task.title.isBlank()) return
        EarnActions.addTask(context, task)
        changed()
    }

    fun changeTask(id: Long, change: JSONObject) {
        if (change.length() == 0) return
        EarnActions.changeTask(context, id, change)
        changed()
    }

    fun addHabit(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        HabitEdits.queue(context).addHabit(trimmed)
        changed()
    }

    /** Puts a habit in a group ("" for none), or ties it to a goal or a task (0 for none). */
    fun link(habit: Long, group: String? = null, goal: Long? = null, task: Long? = null) {
        HabitEdits.queue(context).change(habit, group = group, goalId = goal, taskId = task)
        changed()
    }

    /** A name for an earn item, as setup and Settings show it. */
    fun name(item: EarnItemRef): String = when (item.kind) {
        EarnItemRef.HABIT -> habits.orEmpty().firstOrNull { it.id.toString() == item.id }?.name ?: "a habit"
        EarnItemRef.TASK -> tasks.firstOrNull { it.id.toString() == item.id }?.title ?: "a task"
        else -> item.id
    }
}
