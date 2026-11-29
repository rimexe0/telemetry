package cyou.rime.telemetry.collector

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import cyou.rime.telemetry.collector.ui.PlanScreen
import cyou.rime.telemetry.collector.ui.TelemetryTheme
import cyou.rime.telemetry.collector.ui.panelColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The plan screen: on the first unlock of a day whose plan is not confirmed
 * (today's plan, one tap to confirm), and as the evening review (the day's
 * facts, then tomorrow's plan prefilled, one tap to save). It opens from
 * what the phone saved and is filled in fresh when the server answers. Back
 * closes it; nothing waits on it.
 */
class PlanActivity : ComponentActivity() {
    companion object {
        const val EXTRA_MORNING = "morning"
        const val EXTRA_EVENING = "evening"

        fun evening(context: Context): Intent = Intent(context, PlanActivity::class.java).putExtra(EXTRA_EVENING, true)
        fun today(context: Context): Intent = Intent(context, PlanActivity::class.java)
    }

    private var evening = false
    private var today = ""
    private var planDay = ""
    private var plan by mutableStateOf<EarnPlan?>(null)
    private var tasks by mutableStateOf<List<TaskDef>>(emptyList())
    private var review by mutableStateOf<EarnDay?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT), SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        open(intent)
        setContent {
            TelemetryTheme {
                Box(Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.background)) {
                    val shown = plan ?: return@Box
                    PlanScreen(
                        title = if (evening) "Review" else "Plan",
                        dayLabel = label(if (evening) today else planDay),
                        review = if (evening) (review ?: EarnDay(Earn.parse(NowCache.read(this@PlanActivity)?.json), emptyList(), null, null, null, null, null, emptyList(), null)) else null,
                        reviewLabel = "Today",
                        initial = shown,
                        tasks = tasks,
                        saveLabel = when {
                            evening -> "Save tomorrow's plan"
                            shown.confirmed -> "Save"
                            else -> "Start the day with this plan"
                        },
                        onSave = ::save,
                        onClose = ::finish,
                        onEditTasks = { startActivity(Intent(this@PlanActivity, MainActivity::class.java).setAction(MainActivity.OPEN_TASKS)) },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    private fun open(intent: Intent) {
        evening = intent.getBooleanExtra(EXTRA_EVENING, false)
        val zone = ZoneId.systemDefault()
        today = HomeState.day(Saved.read(this), Instant.now(), zone)
        planDay = if (evening) runCatching { LocalDate.parse(today).plusDays(1).toString() }.getOrDefault(today) else today
        show()
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { EarnActions.flush(this@PlanActivity) }
                runCatching { EarnActions.refresh(this@PlanActivity, today, planDay) }
                if (evening) runCatching { EarnActions.refreshDay(this@PlanActivity, today) }
            }
            show()
        }
    }

    /** From what the phone saved, with the waiting changes on top. */
    private fun show() {
        val actions = EarnActions.queue(this).entries()
        val state = Earn.parse(NowCache.read(this)?.json)
        // Until the task list was fetched once, the tasks in today's state stand in for it.
        val known = EarnLocal.tasks(EarnCache.tasks(this) ?: EarnLocal.tasksFromState(state), actions).orEmpty().filter { !it.archived }
        tasks = known
        val stated = state?.takeIf { it.day == today }?.plan?.let { EarnJson.plan(it.toString(), today) }
        val before = EarnLocal.plan(today, actions) ?: EarnCache.plan(this, today) ?: stated
        val reviewed = if (evening) EarnCache.day(this, today) else null
        val saved = EarnCache.plan(this, planDay) ?: if (evening) reviewed?.tomorrow else stated
        val next = EarnPlans.prefill(planDay, EarnLocal.plan(planDay, actions), saved, known, if (evening) before else null)
        // Keep what the owner is changing; only a first fill or a fresh answer before any change replaces it.
        if (plan == null || plan?.items?.isEmpty() == true) plan = next
        if (evening) review = EarnCache.day(this, today)
    }

    private fun save(edited: EarnPlan) {
        val confirm = !evening
        EarnActions.plan(this, edited.copy(day = planDay), confirm)
        finish()
    }

    private fun label(day: String): String = runCatching {
        DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK).format(LocalDate.parse(day))
    }.getOrDefault(day)
}
