package cyou.rime.telemetry.collector

/**
 * The break's painting (approved 2026-11-29, build/design/break-drops.html):
 * one colour drop per stretch of the pomodoro (about three minutes) lands in
 * turn across the break and spreads into the colour already there, so by the
 * end the screen is a picture of how the pomodoro went. The server says what
 * each stretch was mostly spent on (`session.drops`); breaks without that
 * (offline, windows, free time) get a calm set of blue and grey. Positions
 * and shapes come from [seed], so the painting stays the same when the break
 * screen comes back after a call.
 */
data class BreakPainting(val seed: Int, val kinds: List<String>) {
    companion object {
        /** What a stretch was spent on, as the server names it. */
        const val TASK = "task"
        const val OTHER = "other"
        const val DISTRACTION = "distraction"
        const val NONE = "none"

        /** The calm set, for a break the server has said nothing about. */
        val CALM = listOf(OTHER, NONE, OTHER, OTHER, NONE, OTHER)

        /** Debug builds' made-up pomodoro: mostly the task, a little else. */
        val SAMPLE = listOf(TASK, TASK, OTHER, TASK, TASK, TASK, DISTRACTION, TASK)

        /** More drops than this are thinned evenly (a very long pomodoro). */
        const val MAX_DROPS = 24

        /** The first drop lands once the screen has gone black. */
        const val FIRST_SECONDS = 2.5f

        /** The painting for [session]'s break: its drops, seeded from the session. */
        fun of(session: EarnSession?): BreakPainting {
            val kinds = session?.drops.orEmpty().filter { it.isNotBlank() }.ifEmpty { CALM }
            return BreakPainting(seedOf(session), kinds)
        }

        /** The session's id; a session only this phone knows uses the end of its work instead. */
        fun seedOf(session: EarnSession?): Int {
            session ?: return 19
            val id = if (session.local || session.id <= 0) session.workEnd?.epochSecond ?: 19L else session.id
            return (id xor (id ushr 32)).toInt()
        }

        /** The ink for what a stretch was spent on: task ember, other deep blue, distraction grey-violet, else warm grey. */
        fun color(kind: String): Int = when (kind) {
            TASK -> 0xFFD9672C.toInt()
            OTHER -> 0xFF2F5FA0.toInt()
            DISTRACTION -> 0xFF6F6A78.toInt()
            else -> 0xFF5A5550.toInt()
        }
    }

    /**
     * The drops for a break of [breakSeconds]: where they land (fractions of
     * the width and height), how big they grow (a fraction of the width), when
     * they land (seconds into the break) and how long they take to spread.
     * The last one has spread a little before the break ends.
     */
    fun drops(breakSeconds: Float): List<BreakDrop> {
        val chosen = if (kinds.size <= MAX_DROPS) kinds else List(MAX_DROPS) { kinds[it * kinds.size / MAX_DROPS] }
        if (chosen.isEmpty()) return emptyList()
        // The same random numbers, in the same order, as the approved mock.
        var state = seed.toLong() and 0xFFFFFFFFL
        fun random(): Float {
            state = (state * 1664525L + 1013904223L) and 0xFFFFFFFFL
            return (state.toDouble() / 4294967296.0).toFloat()
        }
        val shapes = chosen.map { kind ->
            val x = 0.1f + 0.8f * random()
            val y = 0.06f + 0.8f * random()
            val radius = 0.32f + 0.3f * random()
            val spread = 18f + 6f * random()
            BreakDrop(x, y, radius, 0f, spread, color(kind), random() * 6.3f, random() * 6.3f, random() * 6.3f)
        }
        val total = breakSeconds.coerceAtLeast(FIRST_SECONDS + 1f)
        val lastStart = (total - 24f - 2f).coerceAtLeast(FIRST_SECONDS)
        val step = if (shapes.size > 1) (lastStart - FIRST_SECONDS) / (shapes.size - 1) else 0f
        return shapes.mapIndexed { index, drop -> drop.copy(start = FIRST_SECONDS + step * index) }
    }
}

/** One drop of the painting. [a0]..[a2] turn its uneven edge. */
data class BreakDrop(
    val x: Float,
    val y: Float,
    val radius: Float,
    val start: Float,
    val spread: Float,
    val color: Int,
    val a0: Float,
    val a1: Float,
    val a2: Float,
) {
    /** How far it has spread at [seconds] into the break, eased: 0 as it lands, 1 when it is done; null before it lands. */
    fun spreadAt(seconds: Float): Float? {
        if (seconds < start) return null
        val p = ((seconds - start) / spread).coerceIn(0f, 1f)
        return 1f - Math.pow((1f - p).toDouble(), 2.4).toFloat()
    }

    /** True while it is still spreading at [seconds] (the screen then redraws more often). */
    fun spreading(seconds: Float): Boolean = seconds >= start - 0.5f && seconds <= start + spread + 0.5f
}
