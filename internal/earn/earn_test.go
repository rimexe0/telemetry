package earn

import (
	"testing"
	"time"

	"github.com/rimexe0/telemetry/internal/budget"
	"github.com/rimexe0/telemetry/internal/policy"
)

const day = "2026-11-30" // a Monday

func config(earn policy.Earn) policy.Config {
	earn.Enabled = true
	return policy.Config{Timezone: "Europe/Istanbul",
		Bedtime: policy.Bedtime{Enabled: true, Start: "23:00", End: "07:00"},
		Earn:    earn}
}

func local(clock string) time.Time {
	location, _ := time.LoadLocation("Europe/Istanbul")
	at, _ := time.ParseInLocation("2006-01-02 15:04", day+" "+clock, location)
	return at.UTC()
}

func ptr[T any](v T) *T { return &v }

var created = local("07:00").AddDate(0, 0, -10)

func japanese() Task {
	return Task{ID: 1, Title: "Japanese", Kind: KindProgressing, MinMinutes: 25, MaxMinutes: 180, DefaultMinutes: 100, CreatedAt: created}
}

func work(id int64, task int64, start string, minutes int, half bool) Session {
	return Session{ID: id, Kind: SessionWork, TaskID: ptr(task), Day: day, StartedAt: local(start), Minutes: minutes, Half: half, BreakMinutes: 5}
}

func TestLevelsAndBank(t *testing.T) {
	in := Inputs{Config: config(policy.Earn{}), Day: day, Tasks: []Task{japanese()},
		Plan:     &Plan{Day: day, Items: []PlanItem{{TaskID: 1, Minutes: 100}}},
		Sessions: []Session{work(1, 1, "09:00", 12, true), work(2, 1, "09:20", 25, false), work(3, 1, "10:00", 25, false)},
	}
	state := Compute(in, local("12:00"))
	task := state.Tasks[0]
	if task.Levels != [3]int{12, 50, 100} {
		t.Fatalf("levels %v", task.Levels)
	}
	if task.Worked != 62 || task.Level != 2 || task.NextLevelIn != 38 || task.Done {
		t.Fatalf("task %+v", task)
	}
	// Two levels, each a third of the 12-minute window.
	if state.Bank.Minutes != 8 {
		t.Fatalf("bank %+v", state.Bank)
	}
	if state.Free {
		t.Fatal("not everything is done")
	}
	if state.Gate.Met || state.CanOpen {
		t.Fatal("no habit yet: the gate holds")
	}
}

func TestGateGroupsRulesAndExpiry(t *testing.T) {
	habits := []budget.Habit{
		{ID: 10, Name: "Outside", Group: "Morning", CreatedAt: created},
		{ID: 11, Name: "Stretch", Group: "Morning", CreatedAt: created},
		{ID: 12, Name: "Anki", CreatedAt: created},
	}
	settings := policy.Earn{
		Required: []policy.EarnItem{{Kind: "group", ID: "Morning"}},
		Rules:    []policy.EarnRule{{Item: policy.EarnItem{Kind: "group", ID: "Morning"}, Minutes: 12, Grayscale: true, Until: "11:00"}},
	}
	tick := func(id, habit int64, clock string) budget.HabitEvent {
		return budget.HabitEvent{ID: id, HabitID: habit, Day: day, Action: budget.ActionTick, At: local(clock)}
	}
	in := Inputs{Config: config(settings), Day: day, Habits: habits, Plan: &Plan{Day: day, Items: []PlanItem{}},
		HabitEvents: []budget.HabitEvent{tick(1, 10, "08:00")}}
	state := Compute(in, local("08:30"))
	if state.Gate.Met || state.Bank.GrayscaleMinutes != 0 {
		t.Fatalf("half a group is not done: %+v %+v", state.Gate, state.Bank)
	}
	in.HabitEvents = append(in.HabitEvents, tick(2, 11, "08:40"))
	state = Compute(in, local("09:00"))
	if !state.Gate.Met || state.Bank.GrayscaleMinutes != 12 || !state.CanOpen {
		t.Fatalf("group done: %+v %+v", state.Gate, state.Bank)
	}
	session, err := NewSession(state, SessionWindow, nil, local("09:00"))
	if err != nil || !session.Grayscale || session.Minutes != 12 {
		t.Fatalf("window %+v %v", session, err)
	}
	// Unspent at 11:00, the rule's minutes are gone.
	state = Compute(in, local("11:00"))
	if state.Bank.GrayscaleMinutes != 0 {
		t.Fatalf("expired: %+v", state.Bank)
	}
}

func TestSessionPhasesHalfAndBreak(t *testing.T) {
	in := Inputs{Config: config(policy.Earn{}), Day: day, Tasks: []Task{japanese()},
		Plan: &Plan{Day: day, Items: []PlanItem{{TaskID: 1, Minutes: 100}}}}
	state := Compute(in, local("09:00"))
	session, err := NewSession(state, SessionWork, ptr(int64(1)), local("09:00"))
	if err != nil || !session.Half || session.Minutes != 12 || session.BreakMinutes != 5 {
		t.Fatalf("first session %+v %v", session, err)
	}
	session.ID = 1
	in.Sessions = []Session{session}
	// A half session has no wind-down; at its end the break starts.
	state = Compute(in, local("09:11"))
	if state.Session.Phase != SessionWork || state.Fact.Phases[0].Kind != policy.EarnWork {
		t.Fatalf("working: %+v", state.Session)
	}
	state = Compute(in, local("09:13"))
	if state.Session.Phase != policy.EarnBreak {
		t.Fatalf("break: %+v", state.Session)
	}
	if _, err := NewSession(state, SessionWork, ptr(int64(1)), local("09:13")); err != ErrInBreak {
		t.Fatalf("nothing starts in a break: %v", err)
	}
	// Extended, it runs the full pomodoro with a wind-down.
	in.Sessions[0].ExtendedAt = ptr(local("09:11"))
	state = Compute(in, local("09:23"))
	if state.Session.Phase != policy.EarnWindDown || !state.Session.WorkEnd.Equal(local("09:25")) {
		t.Fatalf("wind-down: %+v", state.Session)
	}
	if state.Question == nil || state.Question.SessionID != 1 {
		t.Fatal("the question shows in the wind-down")
	}
	decision := policy.Evaluate(in.Config, 1, policy.Facts{Earn: state.Fact}, local("09:23"))
	if decision.Mode != policy.ModeWork || !decision.Focus {
		t.Fatalf("decision %+v", decision)
	}
	decision = policy.Evaluate(in.Config, 1, policy.Facts{Earn: state.Fact}, local("09:27"))
	if decision.Mode != policy.ModeBreak || !decision.Rest {
		t.Fatalf("break decision %+v", decision)
	}
	// The long break comes every fourth work session.
	state = Compute(in, local("09:31"))
	state.WorkSessions = 3
	next, err := NewSession(state, SessionWork, ptr(int64(1)), local("09:31"))
	if err != nil || next.Half || !next.LongBreak || next.BreakMinutes != 15 {
		t.Fatalf("fourth %+v %v", next, err)
	}
}

func TestFreeAndDeadDay(t *testing.T) {
	oneOff := Task{ID: 2, Title: "Add socials", Kind: KindOneOff, MinMinutes: 25, MaxMinutes: 60, DefaultMinutes: 50, CreatedAt: created}
	in := Inputs{Config: config(policy.Earn{Recovery: []string{"Go outside"}}), Day: day, Tasks: []Task{oneOff},
		Plan:   &Plan{Day: day, Items: []PlanItem{{TaskID: 2, Minutes: 50}}},
		Events: []Event{{Day: day, Kind: EventTaskDone, Ref: "2", At: local("10:00")}}}
	state := Compute(in, local("10:05"))
	if !state.Free || state.Bank.Minutes != 12 {
		t.Fatalf("free: %+v", state)
	}
	decision := policy.Evaluate(in.Config, 1, policy.Facts{Earn: state.Fact}, local("10:05"))
	if decision.Mode != policy.ModeLeisure || len(decision.BlockedGroups) != 0 {
		t.Fatalf("free decision %+v", decision)
	}
	// A dead day never becomes free; calm things earn grayscale minutes.
	in.Plan.Dead = true
	in.Events = append(in.Events, Event{Day: day, Kind: EventRecovery, Ref: "Go outside", At: local("11:00")})
	state = Compute(in, local("11:05"))
	if state.Free || !state.Gate.Met || state.Bank.Minutes != 0 || state.Bank.GrayscaleMinutes != 18 {
		t.Fatalf("dead day: free=%v gate=%+v bank=%+v", state.Free, state.Gate, state.Bank)
	}
	if state.Tasks[0].Target != 25 {
		t.Fatalf("dead day target is the minimum: %d", state.Tasks[0].Target)
	}
}

func TestSuggestedPlan(t *testing.T) {
	tasks := []Task{
		japanese(),
		{ID: 3, Title: "Gym", Kind: KindRepeating, Weekdays: budget.Weekdays{2, 4}, CreatedAt: created},
		{ID: 4, Title: "Done once", Kind: KindOneOff, FinishedAt: ptr(created), CreatedAt: created},
	}
	plan := SuggestPlan(tasks, day, &Plan{Items: []PlanItem{{TaskID: 1, Minutes: 120}}}, config(policy.Earn{}).Earn.Filled(), local("23:00"))
	if len(plan.Items) != 1 || plan.Items[0].Minutes != 120 || !plan.Suggested {
		t.Fatalf("plan %+v", plan)
	}
}

func TestLooser(t *testing.T) {
	base := policy.Earn{Enabled: true, Required: []policy.EarnItem{{Kind: "habit", ID: "1"}},
		Rules: []policy.EarnRule{{Item: policy.EarnItem{Kind: "group", ID: "Morning"}, Minutes: 12, Grayscale: true, Until: "11:00"}}}
	looser := []policy.Earn{
		{Enabled: false},
		{Enabled: true, Rules: base.Rules},
		{Enabled: true, Required: base.Required, BreakMinutes: 3, Rules: base.Rules},
		{Enabled: true, Required: base.Required, Rules: []policy.EarnRule{{Item: base.Rules[0].Item, Minutes: 12, Until: "11:00"}}},
		{Enabled: true, Required: base.Required, Rules: []policy.EarnRule{{Item: base.Rules[0].Item, Minutes: 12, Grayscale: true}}},
		{Enabled: true, Required: base.Required, Rules: base.Rules, Recovery: []string{"Nap"}},
	}
	for i, next := range looser {
		if !base.Looser(next) {
			t.Errorf("case %d should be looser", i)
		}
	}
	stricter := policy.Earn{Enabled: true, Required: append(base.Required, policy.EarnItem{Kind: "task", ID: "2"}), BreakMinutes: 10, Rules: base.Rules}
	if base.Looser(stricter) {
		t.Error("more required and longer breaks are not looser")
	}
}
