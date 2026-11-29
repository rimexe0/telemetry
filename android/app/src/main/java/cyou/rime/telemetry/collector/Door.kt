package cyou.rime.telemetry.collector

import android.content.Context
import org.json.JSONObject
import java.time.Instant

/**
 * A door asked for or cancelled on this phone that the server has not
 * answered yet, put over the saved budget so the screens show it at once.
 */
data class DoorPending(val requestedAt: Instant? = null, val cancels: Set<Long> = emptySet()) {
    fun apply(budget: BudgetView?): BudgetView? {
        budget ?: return null
        var door = budget.door
        if (door != null && door.waiting && door.id in cancels) door = null
        val asked = requestedAt
        if (asked != null && (door == null || door.state == "cancelled" || door.state == "ended")) {
            val wait = (budget.settings.waitMinutes * 60).toLong().coerceAtLeast(0)
            door = BudgetDoor(Door.LOCAL_ID, "waiting", asked, asked.plusSeconds(wait), null, null, 0.0, null, budget.borrowingNow)
        }
        return if (door == budget.door) budget else budget.copy(door = door)
    }
}

/**
 * The door (2026-11-26): the one way to open distractions at more than 1×,
 * which replaced the free emergency unlock. Only the server can open one;
 * without it there is no door, and essentials stay open as always.
 *
 * Nothing on the phone waits for it (owner 2026-11-30): "Still want it"
 * shows the wait at once while the request goes in the background, and a
 * cancel takes the door off the screen at once and is sent until the server
 * has it. What the server refuses is said once afterwards.
 */
object Door {
    /** The id of a door asked for here that the server has not answered yet. */
    const val LOCAL_ID = -1L
    private const val PREFS = "telemetry-door"
    private const val KEY_REQUESTED = "requested_at"
    private const val KEY_CANCELS = "cancels"
    private const val KEY_NOTICE = "notice"

    /** How a call to the server went. */
    sealed interface Outcome {
        /** Accepted; [body] is the server's answer. */
        data class Done(val body: JSONObject) : Outcome
        /** Refused (409 and the like), with the server's own words. */
        data class Refused(val message: String) : Outcome
        /** The server could not be reached. */
        data object Unreachable : Outcome
    }

    const val UNREACHABLE = "The server can't be reached, so no door can open now. Calls, maps and the other essentials stay open."

    /** What this phone asked for or cancelled and the server has not answered. */
    fun pending(context: Context): DoorPending {
        val prefs = prefs(context)
        return DoorPending(
            prefs.getLong(KEY_REQUESTED, 0L).takeIf { it > 0 }?.let(Instant::ofEpochMilli),
            prefs.getStringSet(KEY_CANCELS, emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet(),
        )
    }

    /** What the server refused or why it could not be reached, said once. */
    fun takeNotice(context: Context): String? {
        val prefs = prefs(context)
        val message = prefs.getString(KEY_NOTICE, null) ?: return null
        prefs.edit().remove(KEY_NOTICE).apply()
        return message
    }

    /** "Still want it": the wait shows at once, and the request goes in the background. */
    fun ask(context: Context, now: Instant = Instant.now()) {
        val app = context.applicationContext
        val token = now.toEpochMilli()
        prefs(app).edit().putLong(KEY_REQUESTED, token).remove(KEY_NOTICE).commit()
        changed(app)
        Thread {
            val outcome = runCatching { request(app) }.getOrDefault(Outcome.Unreachable)
            val prefs = prefs(app)
            // Cancelled here while it was being asked: the door the server made is cancelled too.
            val cancelledMeanwhile = prefs.getLong(KEY_REQUESTED, 0L) != token
            val edit = prefs.edit()
            if (!cancelledMeanwhile) edit.remove(KEY_REQUESTED)
            when (outcome) {
                is Outcome.Done -> outcome.body.optLong("id").takeIf { cancelledMeanwhile && it > 0 }?.let { id ->
                    edit.putStringSet(KEY_CANCELS, cancels(app) + id.toString())
                }
                is Outcome.Refused -> if (!cancelledMeanwhile) edit.putString(KEY_NOTICE, outcome.message)
                Outcome.Unreachable -> if (!cancelledMeanwhile) edit.putString(KEY_NOTICE, UNREACHABLE)
            }
            edit.commit()
            if (cancelledMeanwhile) runCatching { flush(app) }
            changed(app)
        }.start()
    }

    /** Cancel: the door goes off the screen at once; the cancel is sent until the server has it. */
    fun cancelHere(context: Context, id: Long) {
        val app = context.applicationContext
        val edit = prefs(app).edit().remove(KEY_NOTICE)
        if (id == LOCAL_ID) edit.remove(KEY_REQUESTED) else edit.putStringSet(KEY_CANCELS, cancels(app) + id.toString())
        edit.commit()
        changed(app)
        if (id != LOCAL_ID) Thread { runCatching { flush(app) }; changed(app) }.start()
    }

    /** Sends the cancels waiting on the phone. Blocking IO. */
    @Synchronized
    fun flush(context: Context) {
        for (id in cancels(context).mapNotNull { it.toLongOrNull() }) {
            when (val outcome = cancel(context, id)) {
                Outcome.Unreachable -> return
                is Outcome.Refused -> prefs(context).edit().putStringSet(KEY_CANCELS, cancels(context) - id.toString()).putString(KEY_NOTICE, outcome.message).commit()
                is Outcome.Done -> prefs(context).edit().putStringSet(KEY_CANCELS, cancels(context) - id.toString()).commit()
            }
        }
    }

    private fun cancels(context: Context): Set<String> = prefs(context).getStringSet(KEY_CANCELS, emptySet()).orEmpty().toSet()

    /** The screens follow: Today through the widget's signal, the block screen directly. */
    private fun changed(context: Context) {
        HabitWidgets.changed(context)
        TelemetryAccessibilityService.connected?.doorChanged()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Creates a door on the server that opens after the wait. Blocking IO. */
    private fun request(context: Context): Outcome = call(context, "/v1/device/door", "{}").also { outcome ->
        if (outcome is Outcome.Done) adopt(context) { it.put("door", outcome.body) }
    }

    /** Cancels a door while it waits, at no cost. Blocking IO. */
    private fun cancel(context: Context, id: Long): Outcome = call(context, "/v1/device/door/$id/cancel", "{}").also { outcome ->
        if (outcome is Outcome.Done) adopt(context) { it.put("door", JSONObject.NULL) }
    }

    /**
     * Back on the door screen: a door declined, which counts as returning.
     * When the server cannot be reached it is kept as an observation instead,
     * so the return is not lost. Blocking IO.
     */
    fun back(context: Context, decision: BlockDecision?, pkg: String) {
        if (call(context, "/v1/device/door/back", "{}") is Outcome.Done) return
        val now = java.time.Instant.now()
        PolicyEvents.record(context, "android.policy_door_back", "door-back:${now.toEpochMilli()}", decision, mapOf("package" to pkg, "at" to now.toString()))
    }

    /** Reports grayscale kept off ("decline") or turned back on ("restore"). Blocking IO. */
    fun grayscale(context: Context, action: String): Outcome =
        call(context, "/v1/device/grayscale", JSONObject().put("action", action).put("platform", "android").toString())

    fun outcome(answer: DeviceApi.Answer?): Outcome = when {
        answer == null -> Outcome.Unreachable
        answer.status in 200..299 -> Outcome.Done(runCatching { JSONObject(answer.body) }.getOrElse { JSONObject() })
        // A relay that answers but cannot reach the server is no refusal.
        answer.status >= 500 -> Outcome.Unreachable
        else -> Outcome.Refused(Budget.refusal(answer.body) ?: "The server refused this (${answer.status}).")
    }

    private fun call(context: Context, path: String, body: String): Outcome = outcome(DeviceApi.send(context, "POST", path, body))

    /**
     * Fetches the new state with its timeline; offline, the answer just given
     * is put into the cached budget so the screen shows it.
     */
    private fun adopt(context: Context, patch: (JSONObject) -> Unit) {
        if (NowCache.refresh(context) != null) return
        val cached = NowCache.read(context)?.json?.let { runCatching { JSONObject(it).optJSONObject("budget") }.getOrNull() } ?: return
        patch(cached)
        NowCache.patchBudget(context, cached)
    }
}
