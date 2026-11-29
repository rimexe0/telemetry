package cyou.rime.telemetry.collector

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class EarnDataTest {
    private class Memory : TickStore {
        var json: String? = null
        override fun load(): String? = json
        override fun save(json: String) {
            this.json = json
        }
    }

    private val at = Instant.parse("2026-11-29T10:00:00Z")

    private fun state(session: String = "null", tasks: String? = null) = Earn.fromObject(JSONObject("""
        {"enabled": true, "day": "2026-11-29", "confirmed": true,
         "tasks": ${tasks ?: """[{"id": 3, "title": "Japanese", "target": 90, "worked": 0, "level": 0, "levels": [12, 45, 90], "next_level_in": 12, "started": false}]"""},
         "gate": {"met": true, "needs": []}, "bank": {"minutes": 8, "grayscale_minutes": 0},
         "session": $session, "question": {"session_id": 40, "task": "Japanese", "seen": []},
         "recovery": [{"item": "Go outside", "done": false}],
         "settings": {"work_minutes": 25, "break_minutes": 5, "wind_down_minutes": 2}}
    """.trimIndent()))

    @Test
    fun queueSendsInOrderAndKeepsWhatHasToWait() {
        val queue = EarnQueue(Memory())
        queue.add(EarnQueue.action(EarnAction.START, "POST", "/v1/earn/sessions", JSONObject().put("kind", "work").put("task_id", 3), at))
        queue.add(EarnQueue.action(EarnAction.ANSWER, "POST", "/v1/earn/sessions/40/answer", JSONObject().put("answer", "yes"), at, sessionId = 40))
        val offline = queue.flush { EarnSend.Retry }
        assertEquals(0, offline.sent)
        assertEquals(2, offline.waiting)
        val sent = mutableListOf<String>()
        val online = queue.flush { sent += it.path; EarnSend.Sent(JSONObject().put("id", 41)) }
        assertEquals(listOf("/v1/earn/sessions", "/v1/earn/sessions/40/answer"), sent)
        assertEquals(2, online.sent)
        assertEquals(0, online.waiting)
    }

    @Test
    fun aRefusalIsDroppedWithItsWords() {
        val queue = EarnQueue(Memory())
        queue.add(EarnQueue.action(EarnAction.START, "POST", "/v1/earn/sessions", JSONObject().put("kind", "window"), at))
        val flushed = queue.flush { EarnQueue.outcome(DeviceApi.Answer(409, """{"error":{"detail":"A break is running."}}""")) }
        assertEquals(listOf("A break is running."), flushed.refusals)
        assertEquals(0, flushed.waiting)
        assertTrue(EarnQueue.outcome(null) is EarnSend.Retry)
        assertTrue(EarnQueue.outcome(DeviceApi.Answer(503, "")) is EarnSend.Retry)
    }

    @Test
    fun aTaskAddedOfflineIsChangedAndPlannedWithTheServersId() {
        val queue = EarnQueue(Memory())
        val temporary = queue.nextTemporaryId()
        assertEquals(-1L, temporary)
        queue.add(EarnQueue.action(EarnAction.TASK_ADD, "POST", "/v1/tasks", JSONObject().put("title", "Thesis"), at, creates = temporary))
        assertEquals(-2L, queue.nextTemporaryId())
        queue.add(EarnQueue.action(EarnAction.TASK_CHANGE, "PATCH", "/v1/tasks/$temporary", JSONObject().put("title", "Thesis draft"), at))
        queue.add(EarnQueue.action(EarnAction.PLAN, "PUT", "/v1/earn/plan/2026-11-30",
            EarnPlan("2026-11-30", false, listOf(PlanItem(temporary, 60), PlanItem(3, 30)), false).body(false), at))
        val sent = mutableListOf<Pair<String, String?>>()
        queue.flush { action ->
            sent += action.path to action.body
            EarnSend.Sent(if (action.kind == EarnAction.TASK_ADD) JSONObject().put("task", JSONObject().put("id", 17)) else null)
        }
        assertEquals("/v1/tasks/17", sent[1].first)
        val items = JSONObject(sent[2].second!!).getJSONArray("items")
        assertEquals(17L, items.getJSONObject(0).getLong("task_id"))
        assertEquals(3L, items.getJSONObject(1).getLong("task_id"))
        assertEquals(17L, queue.resolved(temporary))
    }

    @Test
    fun aChangeToATaskTheServerRefusedIsDropped() {
        val queue = EarnQueue(Memory())
        queue.add(EarnQueue.action(EarnAction.TASK_ADD, "POST", "/v1/tasks", JSONObject().put("title", ""), at, creates = -1))
        queue.add(EarnQueue.action(EarnAction.TASK_CHANGE, "PATCH", "/v1/tasks/-1", JSONObject().put("notes", "x"), at))
        val sent = mutableListOf<String>()
        val flushed = queue.flush { sent += it.path; EarnSend.Refused("A task needs a title.") }
        assertEquals(listOf("/v1/tasks"), sent)
        assertEquals(0, flushed.waiting)
    }

    @Test
    fun aStopForTheOfflineSessionKeepsItsPath() {
        val queue = EarnQueue(Memory())
        val stop = EarnQueue.action(EarnAction.STOP, "POST", "/v1/earn/sessions/-1/stop", JSONObject().put("done", true), at, sessionId = EarnLocal.LOCAL_SESSION)
        assertEquals("/v1/earn/sessions/-1/stop", queue.resolve(stop)!!.path)
    }

    @Test
    fun aStartOfflineRunsAsHalfAPomodoroThenWindsDownAndRests() {
        val start = EarnQueue.action(EarnAction.START, "POST", "/v1/earn/sessions", JSONObject().put("kind", "work").put("task_id", 3), at)
        val running = EarnLocal.apply(state(), listOf(start), at.plusSeconds(60))!!.session!!
        assertTrue(running.local)
        assertTrue(running.half)
        assertEquals("work", running.phase)
        assertEquals(at.plusSeconds(750), running.workEnd)
        // Half a pomodoro has no wind-down: it may silently become a full one.
        val late = EarnLocal.apply(state(), listOf(start), at.plusSeconds(700))!!.session!!
        assertEquals("work", late.phase)
        val rest = EarnLocal.apply(state(), listOf(start), at.plusSeconds(800))!!.session!!
        assertTrue(rest.resting)
        assertEquals(at.plusSeconds(750 + 300), rest.breakEnd)
        assertNull(EarnLocal.apply(state(), listOf(start), at.plusSeconds(1100))!!.session)
    }

    @Test
    fun aStartedTaskGetsAFullPomodoro() {
        val tasks = """[{"id": 3, "title": "Japanese", "level": 1, "levels": [12, 45, 90], "next_level_in": 20, "started": true}]"""
        val start = EarnQueue.action(EarnAction.START, "POST", "/v1/earn/sessions", JSONObject().put("kind", "work").put("task_id", 3), at)
        val session = EarnLocal.apply(state(tasks = tasks), listOf(start), at)!!.session!!
        assertFalse(session.half)
        assertEquals(at.plusSeconds(1500), session.workEnd)
        assertEquals("wind_down", EarnLocal.apply(state(tasks = tasks), listOf(start), at.plusSeconds(1400))!!.session!!.phase)
    }

    @Test
    fun aWindowOpensWhatTheBankHolds() {
        val start = EarnQueue.action(EarnAction.START, "POST", "/v1/earn/sessions", JSONObject().put("kind", "window"), at)
        val session = EarnLocal.apply(state(), listOf(start), at)!!.session!!
        assertEquals("open", session.phase)
        assertEquals(at.plusSeconds(8 * 60), session.workEnd)
    }

    @Test
    fun doneStopsTheSessionIntoItsBreakAndMarksTheTask() {
        val server = """{"id": 41, "kind": "work", "task_id": 3, "phase": "work", "started_at": "2026-11-29T10:00:00Z", "work_end": "2026-11-29T10:25:00Z", "break_end": "2026-11-29T10:30:00Z"}"""
        val stop = EarnQueue.action(EarnAction.STOP, "POST", "/v1/earn/sessions/41/stop", JSONObject().put("done", true), at.plusSeconds(600), sessionId = 41)
        val earn = EarnLocal.apply(state(server), listOf(stop), at.plusSeconds(660))!!
        assertTrue(earn.session!!.resting)
        assertEquals(at.plusSeconds(900), earn.session!!.breakEnd)
        assertTrue(earn.tasks.single().done)
    }

    @Test
    fun urgentEndsTheBreakAndAnswersClearTheQuestion() {
        val server = """{"id": 41, "kind": "work", "task_id": 3, "phase": "break", "started_at": "2026-11-29T09:30:00Z", "work_end": "2026-11-29T09:55:00Z", "break_end": "2026-11-29T10:00:30Z"}"""
        val urgent = EarnQueue.action(EarnAction.URGENT, "POST", "/v1/earn/break/urgent", JSONObject(), at)
        val answer = EarnQueue.action(EarnAction.ANSWER, "POST", "/v1/earn/sessions/40/answer", JSONObject().put("answer", "yes"), at, sessionId = 40)
        val recovery = EarnQueue.action(EarnAction.RECOVERY, "POST", "/v1/earn/recovery", JSONObject().put("item", "Go outside"), at)
        val earn = EarnLocal.apply(state(server), listOf(urgent, answer, recovery), at)!!
        assertNull(earn.session)
        assertNull(earn.question)
        assertTrue(earn.recovery.single().done)
    }

    @Test
    fun serverSessionsFollowTheirTimesOffline() {
        val server = """{"id": 41, "kind": "work", "task_id": 3, "phase": "work", "started_at": "2026-11-29T10:00:00Z", "work_end": "2026-11-29T10:25:00Z", "break_end": "2026-11-29T10:30:00Z"}"""
        assertEquals("wind_down", EarnLocal.apply(state(server), emptyList(), Instant.parse("2026-11-29T10:24:00Z"))!!.session!!.phase)
        assertEquals("break", EarnLocal.apply(state(server), emptyList(), Instant.parse("2026-11-29T10:26:00Z"))!!.session!!.phase)
        assertNull(EarnLocal.apply(state(server), emptyList(), Instant.parse("2026-11-29T10:31:00Z"))!!.session)
    }

    @Test
    fun goalsAndTasksShowWaitingChanges() {
        val tasks = EarnJson.tasks("""{"tasks":[{"id": 3, "title": "Japanese", "kind": "repeating", "weekdays": [1,2,3], "min_minutes": 15, "max_minutes": 90, "default_minutes": 45}]}""")!!
        val change = EarnQueue.action(EarnAction.TASK_CHANGE, "PATCH", "/v1/tasks/3", JSONObject().put("default_minutes", 60), at)
        val add = EarnQueue.action(EarnAction.TASK_ADD, "POST", "/v1/tasks", TaskDef(0, "Thesis", null, TaskDef.ONE_OFF, emptyList(), 10, 120, 60, null, null, "", 1, false).toJson(), at, creates = -1)
        val shown = EarnLocal.tasks(tasks, listOf(change, add))!!
        assertEquals(60, shown[0].defaultMinutes)
        assertEquals(listOf(1, 2, 3), shown[0].weekdays)
        assertEquals(-1L, shown[1].id)
        assertEquals(TaskDef.ONE_OFF, shown[1].kind)
        val goals = EarnLocal.goals(EarnJson.goals("""[{"id": 1, "title": "Learn Japanese", "serves": []}]"""),
            listOf(EarnQueue.action(EarnAction.GOAL_CHANGE, "PATCH", "/v1/goals/1", JSONObject().put("archived", true), at)))!!
        assertTrue(goals.single().archived)
    }

    @Test
    fun readsPlansAndDays() {
        val plan = EarnJson.plan("""{"plan":{"day":"2026-11-30","dead":true,"items":[{"task_id":3,"minutes":20}]},"confirmed":false,"suggested":true}""", "2026-11-30")!!
        assertTrue(plan.dead)
        assertTrue(plan.suggested)
        assertEquals(PlanItem(3, 20), plan.items.single())
        val day = EarnJson.day("""{"state":{"enabled":true,"day":"2026-11-29","tasks":[{"id":3,"title":"Japanese","level":2}]},
            "review":{"sessions":[{"kind":"work","task":"Japanese","minutes":25,"answer":"yes"},{"kind":"work","task":"Japanese","started_at":"2026-11-29T11:00:00Z","ended_at":"2026-11-29T11:12:30Z"}],
            "habits":{"done":3,"total":5},"distraction_minutes":42,"breaks":{"taken":4,"urgent":1},"insight":{"text":"Mornings went well."}}}""")!!
        assertEquals(2, day.state!!.tasks.single().level)
        assertEquals(12.5, day.sessions[1].minutes, 0.01)
        assertEquals(3, day.habitsDone)
        assertEquals(1, day.breaksUrgent)
        assertEquals("Mornings went well.", day.insight)
    }

    @Test
    fun readsTheServersDayReview() {
        // As internal/httpapi/earn.go answers GET /v1/earn/day/{day}.
        val day = EarnJson.day("""{"state":{"enabled":true,"day":"2026-11-29","tasks":[{"id":3,"title":"Japanese","level":3,"done":true}]},
            "sessions":[{"id":40,"kind":"work","task_id":3,"task":"Japanese","minutes":25,"answer":"yes","started_at":"2026-11-29T09:00:00Z"},
              {"id":41,"kind":"window","minutes":4,"started_at":"2026-11-29T10:00:00Z","urgent_at":"2026-11-29T10:06:00Z"}],
            "habits":[{"id":1,"name":"Walk","done":true,"group":"Morning routine"},{"id":2,"name":"Read","done":false}],
            "urgent_breaks":1,"answers":{"yes":1,"unanswered":2},"insight":null,
            "tomorrow":{"day":"2026-11-30","dead":false,"items":[{"task_id":3,"minutes":60}],"suggested":true}}""")!!
        assertEquals(1, day.habitsDone)
        assertEquals(2, day.habitsTotal)
        assertEquals(1, day.breaksUrgent)
        assertEquals(mapOf("yes" to 1, "unanswered" to 2), day.answers)
        assertNull(day.insight)
        assertTrue(day.sessions[1].urgentBreak)
        assertEquals(PlanItem(3, 60), day.tomorrow!!.items.single())
        assertTrue(day.tomorrow!!.suggested)
        val confirmed = EarnJson.plan("""{"plan":{"day":"2026-11-30","items":[],"confirmed_at":"2026-11-30T07:00:00Z"},"tasks":[]}""", "2026-11-30")!!
        assertTrue(confirmed.confirmed)
    }

    private fun task(id: Long, kind: String, weekdays: List<Int> = emptyList(), position: Int = 0) =
        TaskDef(id, "T$id", null, kind, weekdays, 10, 90, 45, null, null, "", position, false)

    @Test
    fun theDefaultPlanTakesTheWeekdaysOngoingAndOpenOneOffs() {
        // 2026-11-30 is a Monday (1).
        val tasks = listOf(task(1, TaskDef.REPEATING, listOf(1, 3)), task(2, TaskDef.REPEATING, listOf(2)), task(3, TaskDef.PROGRESSING),
            task(4, TaskDef.ONE_OFF), task(5, TaskDef.ONE_OFF), task(6, TaskDef.REPEATING))
        val before = EarnPlan("2026-11-29", false, listOf(PlanItem(4, 30), PlanItem(5, 30)), true)
        val plan = EarnPlans.default("2026-11-30", tasks, before, done = setOf(5L))
        assertEquals(listOf(1L, 3L, 4L, 6L), plan.items.map { it.taskId })
        assertEquals(45, plan.items[0].minutes)
        assertTrue(plan.suggested)
    }

    @Test
    fun theMinimumIsOfferedOnlyOnADeadDay() {
        val task = task(1, TaskDef.REPEATING)
        assertEquals(15..90, EarnPlans.range(task, dead = false))
        assertEquals(10..90, EarnPlans.range(task, dead = true))
        assertEquals(15, EarnPlans.clamp(10, task, dead = false))
        val plan = EarnPlan("2026-11-30", false, listOf(PlanItem(1, 60)), false)
        assertEquals(10, EarnPlans.withDead(plan, listOf(task), true).items.single().minutes)
        assertEquals(45, EarnPlans.withDead(plan, listOf(task), false).items.single().minutes)
        assertEquals(55, EarnPlans.snap(53f, 15..90))
    }

    @Test
    fun aWaitingPlanWinsOverTheSavedOne() {
        val tasks = listOf(task(1, TaskDef.REPEATING))
        val waiting = EarnPlan("2026-11-30", false, listOf(PlanItem(1, 30)), true)
        val saved = EarnPlan("2026-11-30", false, listOf(PlanItem(1, 60)), false)
        assertEquals(30, EarnPlans.prefill("2026-11-30", waiting, saved, tasks, null).items.single().minutes)
        assertEquals(60, EarnPlans.prefill("2026-11-30", null, saved, tasks, null).items.single().minutes)
        assertEquals(45, EarnPlans.prefill("2026-11-30", null, null, tasks, null).items.single().minutes)
    }
}
