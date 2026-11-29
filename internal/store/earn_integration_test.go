package store

import (
	"testing"
	"time"

	"github.com/rimexe0/telemetry/internal/earn"
)

func TestPostgresGoalsTasksPlansAndPomodoros(t *testing.T) {
	ctx, database := openCleanIntegration(t)
	japanese, job := "Learn Japanese", "An abroad job offer"
	_, goals, err := database.ApplyGoalChanges(ctx, []GoalChange{{Action: "add", Title: &job}, {Action: "add", Title: &japanese}}, "the owner's goals")
	if err != nil || len(goals) != 2 {
		t.Fatalf("goals = %+v, %v", goals, err)
	}
	serves := []int64{goals[0].ID}
	changed, _, err := database.ApplyGoalChanges(ctx, []GoalChange{{Action: "update", ID: &goals[1].ID, Serves: &serves}}, "Japanese serves the job")
	if err != nil {
		t.Fatal(err)
	}
	if listed, _ := database.ListGoals(ctx); listed[1].Serves[0] != goals[0].ID {
		t.Fatalf("serves = %+v", listed)
	}
	if _, err := database.RevertAgentChange(ctx, changed.ID); err != nil {
		t.Fatal(err)
	}
	if listed, _ := database.ListGoals(ctx); len(listed[1].Serves) != 0 {
		t.Fatalf("after revert = %+v", listed)
	}

	title, kind := "Japanese study", earn.KindProgressing
	low, high, def := 25, 180, 90
	_, tasks, err := database.ApplyWorkTaskChanges(ctx, []WorkTaskChange{{Action: "add", Title: &title, Kind: &kind, GoalID: &goals[1].ID,
		MinMinutes: &low, MaxMinutes: &high, DefaultMinutes: &def}}, "the owner's task")
	if err != nil || tasks[0].GoalID == nil || *tasks[0].GoalID != goals[1].ID || tasks[0].MaxMinutes != 180 {
		t.Fatalf("task = %+v, %v", tasks, err)
	}
	bad := 200
	if _, _, err := database.ApplyWorkTaskChanges(ctx, []WorkTaskChange{{Action: "update", ID: &tasks[0].ID, MinMinutes: &bad}}, "x"); err == nil {
		t.Fatal("a minimum above the maximum is refused")
	}

	day := "2026-11-30"
	now := time.Now().UTC().Truncate(time.Second)
	logged, plan, err := database.SaveEarnPlan(ctx, earn.Plan{Day: day, Items: []earn.PlanItem{{TaskID: tasks[0].ID, Minutes: 90}}, ConfirmedAt: &now}, "planned")
	if err != nil || plan.Items[0].Minutes != 90 || plan.ConfirmedAt == nil {
		t.Fatalf("plan = %+v, %v", plan, err)
	}
	if _, _, err := database.SaveEarnPlan(ctx, earn.Plan{Day: day, Dead: true, Items: []earn.PlanItem{}}, "dead day"); err != nil {
		t.Fatal(err)
	}
	if latest, _ := database.EarnPlan(ctx, day); latest == nil || !latest.Dead {
		t.Fatalf("latest plan = %+v", latest)
	}
	_ = logged
	changes, _ := database.ListAgentChanges(ctx, 1)
	if _, err := database.RevertAgentChange(ctx, changes[0].ID); err != nil {
		t.Fatal(err)
	}
	if latest, _ := database.EarnPlan(ctx, day); latest == nil || latest.Dead || len(latest.Items) != 1 {
		t.Fatalf("plan after revert = %+v", latest)
	}

	start := time.Date(2026, 11, 30, 7, 0, 0, 0, time.UTC)
	session, err := database.CreatePomodoro(ctx, earn.Session{Kind: earn.SessionWork, TaskID: &tasks[0].ID, Day: day, StartedAt: start, Minutes: 12, Half: true, BreakMinutes: 5})
	if err != nil || !session.Half {
		t.Fatalf("session = %+v, %v", session, err)
	}
	extended := start.Add(11 * time.Minute)
	answer, note := "yes", "anki and grammar"
	if session, err = database.UpdatePomodoro(ctx, session.ID, PomodoroUpdate{ExtendedAt: &extended, Answer: &answer, Note: &note, AnsweredAt: &extended,
		Insights: []byte(`{"seen":[]}`)}); err != nil || session.ExtendedAt == nil || session.Answer != "yes" {
		t.Fatalf("update = %+v, %v", session, err)
	}
	later := extended.Add(time.Minute)
	if session, _ = database.UpdatePomodoro(ctx, session.ID, PomodoroUpdate{ExtendedAt: &later}); !session.ExtendedAt.Equal(extended) {
		t.Fatal("a time once set is not moved")
	}
	if raw, err := database.PomodoroInsights(ctx, session.ID); err != nil || string(raw) != `{"seen": []}` {
		t.Fatalf("insights = %s, %v", raw, err)
	}
	if sessions, _ := database.Pomodoros(ctx, day, day); len(sessions) != 1 {
		t.Fatalf("sessions = %+v", sessions)
	}
	if _, err := database.RecordEarnEvent(ctx, earn.Event{Day: day, Kind: earn.EventRecovery, Ref: "Go outside", At: start}, "owner"); err != nil {
		t.Fatal(err)
	}
	if events, _ := database.EarnEvents(ctx, day, day); len(events) != 1 || events[0].Ref != "Go outside" {
		t.Fatalf("events = %+v", events)
	}
	if err := database.LearnTaskTargets(ctx, []TaskTarget{{TaskID: tasks[0].ID, Kind: "site", Value: "ankiweb.net"}, {TaskID: tasks[0].ID, Kind: "site", Value: "ankiweb.net"}}); err != nil {
		t.Fatal(err)
	}
	if targets, _ := database.TaskTargets(ctx); len(targets) != 1 {
		t.Fatalf("targets = %+v", targets)
	}
	if _, err := database.SaveInsight(ctx, Insight{Scope: "day", Key: day, Text: "Two pomodoros on Japanese.", Author: "assistant"}); err != nil {
		t.Fatal(err)
	}
	if insight, _ := database.LatestInsight(ctx, "day", day); insight == nil || insight.Text != "Two pomodoros on Japanese." {
		t.Fatalf("insight = %+v", insight)
	}

	// A habit can belong to a group, a goal and a task.
	name, group := "Anki", "Morning"
	_, habits, err := database.ApplyHabitChanges(ctx, []HabitChange{{Action: "add", Name: &name, Group: &group, GoalID: &goals[1].ID, TaskID: &tasks[0].ID}}, "anki")
	if err != nil || habits[0].Group != "Morning" || habits[0].TaskID == nil {
		t.Fatalf("habit = %+v, %v", habits, err)
	}
	zero := int64(0)
	if _, habits, err = database.ApplyHabitChanges(ctx, []HabitChange{{Action: "update", ID: &habits[0].ID, TaskID: &zero}}, "unlink"); err != nil || habits[0].TaskID != nil || habits[0].GoalID == nil {
		t.Fatalf("unlinked = %+v, %v", habits, err)
	}
}
