package cyou.rime.telemetry.collector

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** What the approved policy blocks at one moment, taken from the cached timeline. */
data class BlockDecision(
    val mode: String,
    val reason: String,
    val policyVersion: Long,
    val blockAll: Boolean,
    val blocked: Set<String>,
    val alwaysAllowed: Set<String>,
    /** The wind-down before bedtime: the screen turns grayscale. */
    val grayscale: Boolean = false,
    /** A work session (or a break while its task is not done): the phone's focus mode is on. */
    val focus: Boolean = false,
    /** A break: the break screen covers everything (docs/tasks-and-pomodoro.md). */
    val rest: Boolean = false,
    /**
     * Minutes this phone keeps to the last decision without the server, the settings lock's wait. Above zero
     * the emergency button is not offered either: it opened everything in one tap (owner 2027-01-02).
     */
    val holdMinutes: Long = 0,
) {
    val active: Boolean get() = blockAll || blocked.isNotEmpty()
}

object BlockPolicy {
    private const val CLOCK_TOLERANCE_SECONDS = 600L

    /** The last answer's timeline, parsed once: the block screen asks at every app switch. */
    private class Memo(val json: String, val timeline: JSONArray?)
    @Volatile private var memo: Memo? = null

    private fun timeline(json: String): JSONArray? {
        memo?.let { if (it.json === json || it.json == json) return it.timeline }
        return JSONObject(json).optJSONArray("timeline").also { memo = Memo(json, it) }
    }

    /**
     * The decision covering [now], or null when the cache does not cover it.
     * A missing or out-of-date cache never blocks anything.
     */
    fun at(json: String, now: Instant): BlockDecision? {
        val timeline = timeline(json) ?: return null
        if (timeline.length() == 0) return null
        // Tolerate a device clock running a little behind the server's.
        val first = timeline.getJSONObject(0)
        val firstFrom = Instant.parse(first.getString("from"))
        if (now.isBefore(firstFrom) && !now.isBefore(firstFrom.minusSeconds(CLOCK_TOLERANCE_SECONDS))) {
            return parse(first.getJSONObject("decision"))
        }
        for (index in 0 until timeline.length()) {
            val segment = timeline.getJSONObject(index)
            if (!now.isBefore(Instant.parse(segment.getString("from"))) && now.isBefore(Instant.parse(segment.getString("to")))) {
                return parse(segment.getJSONObject("decision"))
            }
        }
        // Days without the server: a lock that waits holds what was closed for that wait.
        val last = timeline.getJSONObject(timeline.length() - 1)
        val end = Instant.parse(last.getString("to"))
        return parse(last.getJSONObject("decision")).takeIf { !now.isBefore(end) && now.isBefore(end.plusSeconds(it.holdMinutes * 60)) }
    }

    fun parse(decision: JSONObject): BlockDecision = BlockDecision(
        mode = decision.optString("mode"),
        reason = decision.optString("reason"),
        policyVersion = decision.optLong("policy_version"),
        blockAll = decision.optBoolean("block_all"),
        blocked = strings(decision.optJSONObject("blocked")?.optJSONArray("android_packages")),
        alwaysAllowed = strings(decision.optJSONObject("always_allowed")?.optJSONArray("android_packages")),
        grayscale = decision.optBoolean("grayscale"),
        focus = decision.optBoolean("focus"),
        rest = decision.optBoolean("rest"),
        holdMinutes = decision.optLong("hold_minutes"),
    )

    /**
     * When the run of segments covering [now] whose decision matches [wanted]
     * ends, or null when [now] is not in one: how long a break or focus lasts.
     */
    fun runUntil(json: String, now: Instant, wanted: (BlockDecision) -> Boolean): Instant? {
        val timeline = runCatching { timeline(json) }.getOrNull() ?: return null
        var end: Instant? = null
        for (index in 0 until timeline.length()) {
            val segment = timeline.optJSONObject(index) ?: continue
            val from = runCatching { Instant.parse(segment.getString("from")) }.getOrNull() ?: continue
            val to = runCatching { Instant.parse(segment.getString("to")) }.getOrNull() ?: continue
            val match = segment.optJSONObject("decision")?.let { wanted(parse(it)) } == true
            when {
                end == null && match && !now.isBefore(from) && now.isBefore(to) -> end = to
                end != null && match && !from.isAfter(end) -> end = to
                end != null -> return end
            }
        }
        return end
    }

    /** The next moment after [now] at which the cached timeline's decision changes. */
    fun nextChange(json: String, now: Instant): Instant? {
        val timeline = runCatching { timeline(json) }.getOrNull() ?: return null
        for (index in 0 until timeline.length()) {
            val segment = timeline.optJSONObject(index) ?: continue
            val from = runCatching { Instant.parse(segment.getString("from")) }.getOrNull() ?: continue
            val to = runCatching { Instant.parse(segment.getString("to")) }.getOrNull() ?: continue
            if (from.isAfter(now)) return from
            if (to.isAfter(now)) return to
        }
        return null
    }

    /**
     * Every app some decision in the cached timeline closes: the owner's
     * distractions as the server knows them, also while one is open now (in a
     * distraction time or through a door). The counter shows on these.
     */
    fun distractionPackages(json: String): Set<String> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptySet()
        val packages = mutableSetOf<String>()
        root.optJSONObject("decision")?.let { packages += parse(it).blocked }
        val timeline = root.optJSONArray("timeline") ?: return packages
        for (index in 0 until timeline.length()) {
            timeline.optJSONObject(index)?.optJSONObject("decision")?.let { packages += parse(it).blocked }
        }
        return packages
    }

    /**
     * When bedtime ends, if [now] is inside it: the end of the run of bedtime
     * segments covering [now] in the cached timeline.
     */
    fun bedtimeUntil(json: String, now: Instant): Instant? {
        val timeline = runCatching { timeline(json) }.getOrNull() ?: return null
        var end: Instant? = null
        for (index in 0 until timeline.length()) {
            val segment = timeline.getJSONObject(index)
            val from = Instant.parse(segment.getString("from"))
            val to = Instant.parse(segment.getString("to"))
            val bedtime = segment.optJSONObject("decision")?.optString("mode") == "bedtime"
            when {
                end == null && bedtime && !now.isBefore(from) && now.isBefore(to) -> end = to
                end != null && bedtime && !from.isAfter(end) -> end = to
                end != null -> return end
            }
        }
        return end
    }

    /**
     * Whether [pkg] should be blocked. Every mode is followed as the server
     * decided it, including a door that is open (`door`, nothing closed) and a
     * used-up distraction time (`budget_used`, the distractions closed).
     * The owner's essentials, this app and
     * [systemSafe] (launcher, system UI, settings, dialer) are never blocked.
     */
    fun shouldBlock(decision: BlockDecision?, pkg: String, systemSafe: Set<String>): Boolean {
        if (decision == null || pkg.isBlank() || pkg in decision.alwaysAllowed || pkg in systemSafe) return false
        return decision.blockAll || pkg in decision.blocked
    }

    private fun strings(array: JSONArray?): Set<String> {
        if (array == null) return emptySet()
        return (0 until array.length()).map { array.getString(it) }.toSet()
    }
}
