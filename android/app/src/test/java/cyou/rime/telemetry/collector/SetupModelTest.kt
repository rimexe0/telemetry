package cyou.rime.telemetry.collector

import cyou.rime.telemetry.collector.ui.Look
import cyou.rime.telemetry.collector.ui.LookMode
import cyou.rime.telemetry.collector.ui.LookStore
import cyou.rime.telemetry.collector.ui.LookStyle
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupModelTest {
    @Test
    fun anEmptyDraftSendsOnlyEnabled() {
        val json = EarnDraft().toJson()
        assertEquals(setOf("enabled"), json.keys().asSequence().toSet())
        assertFalse(json.getBoolean("enabled"))
    }

    @Test
    fun aDraftReadsBackAsItWasWritten() {
        val draft = EarnDraft(
            enabled = true, workMinutes = 30, windowMinutes = 10,
            required = listOf(EarnItemRef(EarnItemRef.GROUP, "Morning routine"), EarnItemRef(EarnItemRef.HABIT, "12")),
            rules = listOf(EarnRuleDef(EarnItemRef(EarnItemRef.GROUP, "Morning routine"), 12, grayscale = true, until = "11:00")),
            recovery = listOf("Go outside"),
        )
        assertEquals(draft, EarnDraft.of(JSONObject(draft.toJson().toString())))
    }

    @Test
    fun suggestionsStartOffAndChangeOnlyWhatTheyName() {
        val draft = EarnDraft()
        assertFalse(draft.pomodoro)
        val on = draft.withPomodoro(true)
        assertTrue(on.pomodoro)
        assertEquals(25, on.toJson().getInt("work_minutes"))
        assertEquals(EarnDraft(), on.withPomodoro(false))

        val rule = draft.groupRule("Morning routine")
        assertFalse(draft.hasRule(rule))
        val withRule = draft.withRule(rule, true).withRule(rule, true)
        assertEquals(1, withRule.rules.size)
        val saved = withRule.toJson().getJSONArray("rules").getJSONObject(0)
        assertEquals("group", saved.getJSONObject("item").getString("kind"))
        assertEquals(12, saved.getInt("minutes"))
        assertTrue(saved.getBoolean("grayscale"))
        assertEquals("11:00", saved.getString("until"))
        assertTrue(withRule.withRule(rule, false).rules.isEmpty())
    }

    @Test
    fun calmThingsAreKeptOnceWhateverTheirCase() {
        val draft = EarnDraft().withCalm("Go outside", true).withCalm("go outside", true).withCalm("  ", true)
        assertEquals(listOf("go outside"), draft.recovery)
        assertTrue(draft.withCalm("Go Outside", false).recovery.isEmpty())
    }

    @Test
    fun readyNamesWhatMustBeDoneFirst() {
        assertEquals("Required: any one habit", SetupSummary.required(EarnDraft()) { it.id })
        val draft = EarnDraft(required = listOf(EarnItemRef(EarnItemRef.GROUP, "Morning routine")))
        assertEquals("Required: Morning routine", SetupSummary.required(draft) { it.id })
        assertEquals("1 goal · 2 tasks · 0 groups", SetupSummary.setUp(1, 2, 0))
    }

    @Test
    fun stepsCountSixAndReadyIsUnnumbered() {
        assertEquals("Setup · 1 of 6", SetupScreen.CONNECT.step)
        assertEquals("Setup · 6 of 6", SetupScreen.EARNING.step)
        assertEquals("", SetupScreen.READY.step)
        assertNull(SetupScreen.READY.next())
        assertNull(SetupScreen.CONNECT.previous())
        assertEquals(SetupScreen.CONNECT, SetupScreen.of(SetupStep.PAIR))
        assertEquals(SetupScreen.PERMISSIONS, SetupScreen.of(SetupStep.BLOCKING))
    }

    @Test
    fun continueNeedsOnlyTheRequiredRows() {
        assertFalse(SetupPermissions.required(emptySet()))
        assertTrue(SetupPermissions.required(setOf("usage", "start")))
    }

    @Test
    fun theLookDefaultsToThePanelAsThePhoneIsSet() {
        assertEquals(Look(LookStyle.PANEL, LookMode.SYSTEM), LookStore.parse(null, null))
        assertEquals(Look(LookStyle.YOU, LookMode.DARK), LookStore.parse("you", "dark"))
        assertEquals(Look(LookStyle.PANEL, LookMode.SYSTEM), LookStore.parse("other", "dusk"))
        assertTrue(Look(mode = LookMode.SYSTEM).dark(systemDark = true))
        assertFalse(Look(mode = LookMode.LIGHT).dark(systemDark = true))
    }

    @Test
    fun aHabitsGroupGoalAndTaskAreSentAndClearedAsTheServerReadsThem() {
        val set = HabitEdit("k", HabitEdit.CHANGE, 4, group = "Morning routine", goalId = 7, taskId = 3)
        val body = JSONObject(set.request().third)
        assertEquals("Morning routine", body.getString("group"))
        assertEquals(7, body.getLong("goal_id"))
        assertEquals(3, body.getLong("task_id"))
        val cleared = JSONObject(HabitEdit("k", HabitEdit.CHANGE, 4, group = "", goalId = 0, taskId = 0).request().third)
        assertEquals("", cleared.getString("group"))
        assertTrue(cleared.isNull("goal_id"))
        assertTrue(cleared.isNull("task_id"))
        val untouched = JSONObject(HabitEdit("k", HabitEdit.CHANGE, 4, name = "Anki").request().third)
        assertFalse(untouched.has("group") || untouched.has("goal_id") || untouched.has("task_id"))
    }

    @Test
    fun aWaitingLinkShowsOnTheHabitAtOnce() {
        val list = HabitList(listOf(HabitDef(4, "Anki", 0, emptySet(), false, goalId = 2)), emptyList())
        val linked = EditQueue.apply(list, listOf(HabitEdit("k", HabitEdit.CHANGE, 4, group = "Evening", taskId = 9)))!!.habits.single()
        assertEquals("Evening", linked.group)
        assertEquals(2L, linked.goalId)
        assertEquals(9L, linked.taskId)
        val cleared = EditQueue.apply(list, listOf(HabitEdit("k", HabitEdit.CHANGE, 4, goalId = 0)))!!.habits.single()
        assertNull(cleared.goalId)
    }

    @Test
    fun habitsReadTheirLinks() {
        val list = HabitJson.list("""{"habits":[{"id":4,"name":"Anki","weekdays":[],"group":"Evening","goal_id":2,"task_id":null}],"reasons":[]}""")!!
        val habit = list.habits.single()
        assertEquals("Evening", habit.group)
        assertEquals(2L, habit.goalId)
        assertNull(habit.taskId)
    }
}
