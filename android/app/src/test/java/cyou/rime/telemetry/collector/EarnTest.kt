package cyou.rime.telemetry.collector

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class EarnTest {
    // The state example from docs/tasks-and-pomodoro.md, filled in.
    private val json = """
        {"decision":{"mode":"work","focus":true},"earn":{
          "enabled": true, "day": "2026-11-29", "dead": false, "confirmed": true,
          "tasks": [{"id": 3, "title": "Japanese", "goal": "Learn Japanese",
            "target": 90, "worked": 40, "level": 1, "levels": [12, 45, 90],
            "next_level_in": 5, "done": false, "started": true},
            {"id": 4, "title": "Thesis", "goal": "", "target": 60, "worked": 0, "level": 0, "levels": [12, 30, 60],
            "next_level_in": 12, "done": false, "started": false}],
          "gate": {"met": false, "needs": ["Morning routine", {"kind": "task", "id": "3", "title": "Japanese"}]},
          "bank": {"minutes": 8, "grayscale_minutes": 4, "expires": [{"minutes": 4, "at": "2026-11-29T07:10:00Z", "grayscale": true, "expires": "2026-11-29T08:00:00Z", "reason": "Morning routine"}]},
          "free": false,
          "session": {"id": 41, "kind": "work", "task_id": 3, "phase": "wind_down",
            "started_at": "2026-11-29T10:00:00Z", "work_end": "2026-11-29T10:25:00Z", "break_end": "2026-11-29T10:30:00Z", "half": false,
            "phase_end": "2026-11-29T10:25:00Z", "number": 3, "long_break": false, "wind_down": "2026-11-29T10:23:00Z", "task": "Japanese"},
          "question": {"session_id": 40, "task": "Japanese", "seen": [{"name": "ankiweb.net", "minutes": 12}],
            "insights": {"items": [{"name": "ankiweb.net", "kind": "site", "minutes": 12, "on_task": true}, {"name": "YouTube", "minutes": 4, "on_task": false}],
              "share_on_task": 0.75, "covered_attempts": 2, "rabbit_hole": {"name": "YouTube", "minutes": 4}}},
          "recovery": [{"item": "Go outside", "done": true}, {"item": "Stretch", "done": false}],
          "settings": {"work_minutes": 25, "break_minutes": 5, "long_break_minutes": 15, "long_break_every": 4, "wind_down_minutes": 2, "window_minutes": 12}
        }}
    """.trimIndent()

    @Test
    fun readsTheContractsState() {
        val earn = Earn.parse(json)!!
        assertTrue(earn.enabled)
        assertEquals("2026-11-29", earn.day)
        assertEquals(2, earn.tasks.size)
        val japanese = earn.tasks[0]
        assertEquals(3L, japanese.id)
        assertEquals("Learn Japanese", japanese.goal)
        assertEquals(listOf(12, 45, 90), japanese.levels)
        assertFalse(earn.gate.met)
        assertEquals(listOf("Morning routine", "Japanese"), earn.gate.needs)
        assertEquals(12.0, earn.bank.total, 0.001)
        assertEquals(Instant.parse("2026-11-29T08:00:00Z"), earn.bank.expires.single().at)
        val session = earn.session!!
        assertEquals(41L, session.id)
        assertTrue(session.windDown)
        assertTrue(session.working)
        assertEquals(Instant.parse("2026-11-29T10:30:00Z"), session.breakEnd)
        assertEquals(Instant.parse("2026-11-29T10:23:00Z"), session.windDownAt)
        val question = earn.question!!
        assertEquals(40L, question.sessionId)
        assertEquals("ankiweb.net", question.seen.single().name)
        assertEquals(0.75, question.insights!!.shareOnTask!!, 0.001)
        assertEquals(2, question.insights!!.coveredAttempts)
        assertEquals("YouTube", question.insights!!.rabbitHole!!.name)
        assertEquals(false, question.insights!!.items[1].onTask)
        assertEquals(listOf(true, false), earn.recovery.map { it.done })
        assertEquals(12, earn.settings.windowMinutes)
        assertEquals(6, earn.settings.recoveryMinutes)
    }

    @Test
    fun readsTheServersQuestionInsights() {
        // As internal/httpapi/earn.go sends them: seen items with known, the share on the task.
        val question = Earn.question(JSONObject("""{"session_id": 40, "task_id": 3, "task": "Japanese", "from": "2026-11-29T09:00:00Z", "to": "2026-11-29T09:25:00Z",
            "insights": {"seen": [{"kind": "site", "name": "ankiweb.net", "minutes": 18, "device": "mac", "known": true},
              {"kind": "app", "name": "Discord", "minutes": 5, "device": "phone", "known": false}],
              "minutes": 25, "on_task_share": 0.72, "distraction_minutes": 3, "rabbit_hole": {"kind": "app", "name": "Discord", "minutes": 5, "known": false}}}"""))
        val insights = question.insights!!
        assertEquals(listOf("ankiweb.net", "Discord"), insights.items.map { it.name })
        assertEquals(listOf(true, false), insights.items.map { it.onTask })
        assertEquals(0.72, insights.shareOnTask!!, 0.001)
        assertEquals(3.0, insights.distractionMinutes, 0.001)
        assertEquals("Discord", insights.rabbitHole!!.name)
        assertFalse(insights.missing)
    }

    @Test
    fun readsCanOpen() {
        val earn = Earn.fromObject(JSONObject("""{"enabled": true, "can_open": false, "open_reason": "Breaks are for rest.", "suggested": true}"""))
        assertEquals(false, earn.canOpen)
        assertEquals("Breaks are for rest.", earn.openReason)
        assertTrue(earn.suggested)
        assertNull(Earn.fromObject(JSONObject("""{"enabled": true}""")).canOpen)
    }

    @Test
    fun noEarnMeansOff() {
        assertNull(Earn.parse("""{"decision":{"mode":"closed"}}"""))
        assertFalse(Earn.enabled("""{"earn":{"enabled":false}}"""))
        assertFalse(Earn.enabled(null))
        assertTrue(Earn.enabled(json))
    }

    @Test
    fun settingsFallBackToTheirDefaults() {
        val settings = Earn.settings(JSONObject("""{"work_minutes": 30}"""))
        assertEquals(30, settings.workMinutes)
        assertEquals(15, settings.windowMinutes)
        assertEquals(30, settings.freeMinutes)
        assertEquals(5, settings.freeBreakMinutes)
        assertEquals(7, settings.recoveryMinutes)
    }

    @Test
    fun insightsReadAppsSitesAndThreadsWhenThereAreNoItems() {
        val insights = Earn.insights(JSONObject("""{"apps":[{"name":"Anki","minutes":3}],"sites":[{"domain":"jisho.org","minutes":9}],"threads":[{"title":"Fix the widget","minutes":5}],"share_on_task":80,"rabbit_hole":"reddit.com"}"""))
        assertEquals(listOf("jisho.org", "Fix the widget", "Anki"), insights.items.map { it.name })
        assertEquals("site", insights.items[0].kind)
        assertEquals(0.8, insights.shareOnTask!!, 0.001)
        assertEquals("reddit.com", insights.rabbitHole!!.name)
    }

    @Test
    fun nextUnlockSpeaksInPomodorosNeverTheRatio() {
        val earn = Earn.parse(json)!!
        assertEquals("One more pomodoro → next unlock", EarnText.nextUnlock(earn.tasks[0], earn.settings))
        assertEquals("Half a pomodoro → first unlock", EarnText.nextUnlock(earn.tasks[1], earn.settings))
        val far = earn.tasks[0].copy(level = 2, nextLevelIn = 45.0)
        assertEquals("2 more pomodoros → the last unlock", EarnText.nextUnlock(far, earn.settings))
        assertEquals("Done for today", EarnText.nextUnlock(earn.tasks[0].copy(done = true), earn.settings))
    }

    @Test
    fun levelBarFillsByLevelsNotMinutes() {
        val task = EarnTask(1, "T", "", 90, 40.0, 1, listOf(12, 45, 90), 5.0, done = false, started = true)
        // Level 1 reached, 28 of the 33 minutes to level 2: one third plus most of the next.
        assertEquals((1 + 28.0 / 33.0) / 3.0, EarnText.levelShare(task).toDouble(), 0.001)
        assertEquals(0f, EarnText.levelShare(task.copy(level = 0, worked = 0.0, nextLevelIn = 12.0)))
        assertEquals(1f, EarnText.levelShare(task.copy(done = true)))
    }

    @Test
    fun bankAndGateWords() {
        val earn = Earn.parse(json)!!
        assertEquals("12 min ready · 4 min in grayscale", EarnText.bank(earn.bank))
        assertEquals("Nothing ready yet", EarnText.bank(EarnBank(0.0, 0.0, emptyList())))
        assertEquals("Distractions open after: Morning routine, Japanese", EarnText.gate(earn.gate, dead = false))
        assertEquals("Distractions open after one calm thing", EarnText.gate(EarnGate(false, emptyList()), dead = true))
        assertNull(EarnText.gate(EarnGate(true, emptyList()), dead = false))
    }

    @Test
    fun decisionCarriesFocusAndRest() {
        val decision = BlockPolicy.parse(JSONObject("""{"mode":"break","block_all":true,"rest":true,"focus":true}"""))
        assertTrue(decision.rest)
        assertTrue(decision.focus)
        assertTrue(decision.blockAll)
        assertFalse(BlockPolicy.parse(JSONObject("""{"mode":"closed"}""")).rest)
    }

    @Test
    fun runUntilFollowsTheBreakAcrossSegments() {
        val timeline = """{"timeline":[
            {"from":"2026-11-29T10:00:00Z","to":"2026-11-29T10:25:00Z","decision":{"mode":"work","focus":true}},
            {"from":"2026-11-29T10:25:00Z","to":"2026-11-29T10:27:00Z","decision":{"mode":"break","rest":true,"focus":true}},
            {"from":"2026-11-29T10:27:00Z","to":"2026-11-29T10:30:00Z","decision":{"mode":"break","rest":true}},
            {"from":"2026-11-29T10:30:00Z","to":"2026-11-29T12:00:00Z","decision":{"mode":"closed"}}]}"""
        val at = Instant.parse("2026-11-29T10:26:00Z")
        assertEquals(Instant.parse("2026-11-29T10:30:00Z"), BlockPolicy.runUntil(timeline, at) { it.rest })
        assertEquals(Instant.parse("2026-11-29T10:27:00Z"), BlockPolicy.runUntil(timeline, at) { it.focus })
        assertNull(BlockPolicy.runUntil(timeline, Instant.parse("2026-11-29T11:00:00Z")) { it.rest })
        assertEquals(Instant.parse("2026-11-29T10:27:00Z"), BlockPolicy.nextChange(timeline, at))
        assertNotNull(BlockPolicy.at(timeline, at)?.rest)
    }
}
