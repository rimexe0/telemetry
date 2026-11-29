package cyou.rime.telemetry.collector

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cyou.rime.telemetry.collector.ui.EarnHandlers
import cyou.rime.telemetry.collector.ui.EarnToday
import cyou.rime.telemetry.collector.ui.PText
import cyou.rime.telemetry.collector.ui.SessionHandlers
import cyou.rime.telemetry.collector.ui.SessionScreen
import cyou.rime.telemetry.collector.ui.Small
import cyou.rime.telemetry.collector.ui.TelemetryTheme
import cyou.rime.telemetry.collector.ui.panelColors
import cyou.rime.telemetry.collector.ui.tapRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Telemetry in a bubble: the running session when one runs, else today's
 * tasks and distractions, from what the phone saved.
 */
class BubbleActivity : ComponentActivity() {
    private var now by mutableStateOf(Instant.now())
    private var earn by mutableStateOf<EarnState?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        read()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { HabitWidgets.version.collect { read() } }
                while (true) {
                    delay(1_000L)
                    read()
                }
            }
        }
        val app = this
        val handlers = EarnHandlers(
            start = { id -> EarnActions.startWork(app, id) },
            openWindow = { EarnActions.startWindow(app) },
            openSession = {},
            recovery = { item -> EarnActions.recovery(app, item) },
            editTasks = { openApp(MainActivity.OPEN_TASKS) },
            plan = { startActivity(PlanActivity.today(app)) },
            review = { startActivity(PlanActivity.evening(app)) },
        )
        val sessionHandlers = SessionHandlers(
            close = { openApp(null) },
            done = { EarnActions.stop(app, it.id, done = true) },
            stop = { EarnActions.stop(app, it.id, done = false) },
            answer = { id, value -> EarnActions.answer(app, id, value) },
        )
        setContent {
            TelemetryTheme {
                val state = earn
                val session = state?.session
                LaunchedEffect(Unit) { read() }
                if (state != null && session != null) {
                    SessionScreen(state, session, state.question, now, sessionHandlers)
                } else {
                    Column(Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState()).padding(12.dp)) {
                        if (state != null) EarnToday(state, now, handlers, eveningReview = false)
                        else Small("Earned distractions are off.")
                        cyou.rime.telemetry.collector.ui.BigButton("Open Telemetry", filled = false) { openApp(null) }
                    }
                }
                Box(Modifier)
            }
        }
    }

    private fun read() {
        now = Instant.now()
        earn = EarnLocal.apply(Earn.parse(NowCache.read(this)?.json), EarnActions.queue(this).entries(), now)?.takeIf { it.enabled }
    }

    private fun openApp(action: String?) {
        startActivity(Intent(this, MainActivity::class.java).apply { action?.let { setAction(it) } }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
