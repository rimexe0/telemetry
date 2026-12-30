package cyou.rime.telemetry.collector

import android.content.Context

/**
 * Root, one of the extra securities: blocked apps turn gray, and a watcher
 * puts blocking back when it is switched off in Android's settings. Asked for
 * only when the owner switches it on (owner 2026-12-30); one switch turns on
 * both. The panel decides what is blocked.
 */
object BlockingSetup {
    data class State(
        val on: Boolean,
        /** The apps that Android itself says are gray now. */
        val gray: Set<String>,
        /** Blocked apps that should be gray and are not. */
        val missing: Set<String>,
        /** What went wrong, or empty. */
        val problem: String,
    )

    /**
     * Asks for root, turns both on and grays out what is blocked right now,
     * not at the next check. Still off when root was refused. Blocking IO.
     */
    fun turnOn(context: Context): State {
        if (!AppSuspender.setEnabled(context, true)) return state(context)
        // Before the watcher starts: it would take most of a minute to do the same.
        AppSuspender.reconcile(context, decision(context))
        GuardRoot.setEnabled(context, true)
        return state(context)
    }

    /** Turns both off and lifts every gray-out. Blocking IO. */
    fun turnOff(context: Context): State {
        GuardRoot.setEnabled(context, false)
        AppSuspender.setEnabled(context, false)
        return state(context)
    }

    /** What is on and what Android shows as gray, without asking root. */
    fun state(context: Context): State {
        val on = AppSuspender.enabled(context) || GuardRoot.enabled(context)
        val wanted = if (on) AppSuspender.wantedNow(context, decision(context)) else emptySet()
        val gray = AppSuspender.gray(context, wanted)
        return State(on, gray, wanted - gray, if (on) (AppSuspender.lastError(context) ?: GuardRoot.lastError(context)).orEmpty() else "")
    }

    /** The decision in force from the saved answer. */
    fun decision(context: Context): BlockDecision? = NowCache.read(context)?.let { BlockPolicy.current(context, it.json) }
}
