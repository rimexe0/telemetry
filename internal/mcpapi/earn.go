package mcpapi

import (
	"context"
	"encoding/json"
	"errors"
	"strconv"
	"strings"
	"time"

	"github.com/modelcontextprotocol/go-sdk/mcp"
	"github.com/rimexe0/telemetry/internal/budget"
	"github.com/rimexe0/telemetry/internal/earn"
	"github.com/rimexe0/telemetry/internal/store"
)

const earnNotes = "Earned distractions and pomodoros (owner decision 2026-11-29, tasks-and-pomodoro.md). Goals are big things the owner wants and link to each other (serves). " +
	"Tasks serve goals and are measured by time worked for now. Each day has a plan: tasks with target minutes (between the task's min and max; the minimum is only for a dead day). " +
	"Each task has three levels: L1 is half a pomodoro of work, L2 half the target, L3 the target (done); each level reached banks a third of window_minutes. " +
	"Distractions start the day closed. They open only in a window session spent from the bank (after the gate: the required habits, groups or tasks, or any one habit), " +
	"or freely once every planned task is done (still in free sessions with breaks). Habits and habit groups bank minutes through unlock rules. " +
	"Work runs in pomodoros; every session is followed by a break that is sacred rest: nothing is shown then, and the system never shortens it. " +
	"In a work session's last minutes (wind-down) the devices ask whether it was for the task and show what was seen. A dead day is a recovery day: calm things earn short grayscale windows. " +
	"Missing data is never inactivity. Report facts plainly and never scold; starting is the hard part for this owner, and stopping is never encouraged."

type EarnTodayInput struct {
	Day string `json:"day,omitempty" jsonschema:"a budget day YYYY-MM-DD; default today"`
}

type EarnTodayOutput struct {
	State earn.State `json:"state"`
	Notes string     `json:"notes"`
}

type TasksOutput struct {
	Goals   []earn.Goal        `json:"goals"`
	Tasks   []earn.Task        `json:"tasks"`
	Targets []store.TaskTarget `json:"targets" jsonschema:"what each task's work looks like, learned from the owner's answers"`
	Notes   string             `json:"notes"`
}

type PomodorosInput struct {
	From string `json:"from,omitempty" jsonschema:"first day YYYY-MM-DD; default six days before to"`
	To   string `json:"to,omitempty" jsonschema:"last day YYYY-MM-DD, included; default today"`
}

type PomodoroIO struct {
	earn.Session
	Task     string          `json:"task,omitempty"`
	Insights json.RawMessage `json:"insights,omitempty" jsonschema:"what the records showed in the session, kept when it ended"`
}

type PomodorosOutput struct {
	Sessions []PomodoroIO `json:"sessions"`
	Events   []earn.Event `json:"events" jsonschema:"tasks marked done or undone, calm things, breaks ended as urgent"`
	Days     []DaySummary `json:"days"`
	Notes    string       `json:"notes"`
}

// DaySummary is a day of the range in a few numbers.
type DaySummary struct {
	Day          string           `json:"day"`
	Dead         bool             `json:"dead"`
	Confirmed    bool             `json:"confirmed"`
	Tasks        []earn.TaskState `json:"tasks"`
	Free         bool             `json:"free"`
	WorkSessions int              `json:"work_sessions"`
	Earned       float64          `json:"earned_minutes"`
	Spent        float64          `json:"spent_minutes"`
	Insight      *store.Insight   `json:"insight,omitempty"`
}

type ChangeGoalsInput struct {
	Changes []store.GoalChange `json:"changes" jsonschema:"add or update goals: {action, id, title, serves: [goal ids], position, archived}"`
	Reason  string             `json:"reason" jsonschema:"the owner's words where possible"`
}

type ChangeWorkTasksInput struct {
	Changes []store.WorkTaskChange `json:"changes" jsonschema:"add or update tasks: {action, id, title, goal_id (0 clears), kind one_off|repeating|progressing, weekdays, min_minutes, max_minutes, default_minutes, level2_minutes, level3_minutes, notes, position, archived, finished}"`
	Reason  string                 `json:"reason" jsonschema:"the owner's words where possible"`
}

type SetPlanInput struct {
	Day     string          `json:"day" jsonschema:"the budget day YYYY-MM-DD, today or later"`
	Dead    bool            `json:"dead,omitempty" jsonschema:"a dead (recovery) day: only when the owner says so"`
	Items   []earn.PlanItem `json:"items" jsonschema:"tasks with target minutes"`
	Confirm bool            `json:"confirm,omitempty" jsonschema:"the owner confirmed this plan"`
	Reason  string          `json:"reason" jsonschema:"the owner's words where possible"`
}

type SaveInsightInput struct {
	Scope string `json:"scope" jsonschema:"session, day, week or month"`
	Key   string `json:"key" jsonschema:"a session id; a day YYYY-MM-DD; a week's Monday YYYY-MM-DD; a month YYYY-MM"`
	Text  string `json:"text" jsonschema:"a few plain sentences the owner reads in the review: patterns, what helped, one suggestion; never scold"`
}

func addEarnTools(server *mcp.Server, repository store.Repository, budgets store.BudgetStore, earns store.EarnStore, now func() time.Time) {
	stateFor := func(ctx context.Context, day string) (earn.State, error) {
		at := now().UTC()
		config, _, err := store.PolicyInForce(ctx, repository)
		if err != nil {
			return earn.State{}, err
		}
		if day == "" {
			day = budget.DayOf(config, at)
		}
		if _, err := time.Parse("2006-01-02", day); err != nil {
			return earn.State{}, errors.New("day is YYYY-MM-DD")
		}
		inputs, err := store.LoadEarnInputs(ctx, budgets, earns, config, day)
		if err != nil {
			return earn.State{}, err
		}
		if end := budget.DayEnd(config, day); end.Before(at) {
			at = end.Add(-time.Second)
		}
		return earn.Compute(inputs, at), nil
	}
	mcp.AddTool(server, &mcp.Tool{
		Name:        "today",
		Description: "The earn day: the plan's tasks with worked minutes and levels, the gate, the bank of earned minutes, free mode, the running pomodoro and its phase, the question waiting for an answer, and the settings. " + earnNotes,
	}, func(ctx context.Context, _ *mcp.CallToolRequest, input EarnTodayInput) (*mcp.CallToolResult, EarnTodayOutput, error) {
		state, err := stateFor(ctx, input.Day)
		if err != nil {
			return nil, EarnTodayOutput{}, err
		}
		return nil, EarnTodayOutput{State: state, Notes: earnNotes}, nil
	})
	mcp.AddTool(server, &mcp.Tool{
		Name:        "goals_and_tasks",
		Description: "The owner's goals (with the goals each serves), tasks, and what each task's work looks like. " + earnNotes,
	}, func(ctx context.Context, _ *mcp.CallToolRequest, _ struct{}) (*mcp.CallToolResult, TasksOutput, error) {
		output := TasksOutput{Notes: earnNotes}
		var err error
		if output.Goals, err = earns.ListGoals(ctx); err != nil {
			return nil, TasksOutput{}, err
		}
		if output.Tasks, err = earns.ListWorkTasks(ctx); err != nil {
			return nil, TasksOutput{}, err
		}
		if output.Targets, err = earns.TaskTargets(ctx); err != nil {
			return nil, TasksOutput{}, err
		}
		return nil, output, nil
	})
	mcp.AddTool(server, &mcp.Tool{
		Name:        "pomodoros",
		Description: "Pomodoro sessions in a range of days (up to 62) with their answers and kept insights, the day's events, and each day in a few numbers with the insight written for it. Use it to review a day, a week or a month. " + earnNotes,
	}, func(ctx context.Context, _ *mcp.CallToolRequest, input PomodorosInput) (*mcp.CallToolResult, PomodorosOutput, error) {
		at := now().UTC()
		config, _, err := store.PolicyInForce(ctx, repository)
		if err != nil {
			return nil, PomodorosOutput{}, err
		}
		to := input.To
		if to == "" {
			to = budget.DayOf(config, at)
		}
		from := input.From
		if from == "" {
			from = budget.AddDays(to, -6)
		}
		first, err1 := time.Parse("2006-01-02", from)
		last, err2 := time.Parse("2006-01-02", to)
		if err1 != nil || err2 != nil || last.Before(first) || last.Sub(first) > 62*24*time.Hour {
			return nil, PomodorosOutput{}, errors.New("from and to are YYYY-MM-DD, at most 62 days apart")
		}
		output := PomodorosOutput{Sessions: []PomodoroIO{}, Days: []DaySummary{}, Notes: earnNotes}
		tasks, err := earns.ListWorkTasks(ctx)
		if err != nil {
			return nil, PomodorosOutput{}, err
		}
		titles := map[int64]string{}
		for _, task := range tasks {
			titles[task.ID] = task.Title
		}
		sessions, err := earns.Pomodoros(ctx, from, to)
		if err != nil {
			return nil, PomodorosOutput{}, err
		}
		for _, session := range sessions {
			item := PomodoroIO{Session: session}
			if session.TaskID != nil {
				item.Task = titles[*session.TaskID]
			}
			if raw, err := earns.PomodoroInsights(ctx, session.ID); err == nil && len(raw) > 0 {
				item.Insights = raw
			}
			output.Sessions = append(output.Sessions, item)
		}
		if output.Events, err = earns.EarnEvents(ctx, from, to); err != nil {
			return nil, PomodorosOutput{}, err
		}
		for day := from; day <= to; day = budget.AddDays(day, 1) {
			state, err := stateFor(ctx, day)
			if err != nil {
				return nil, PomodorosOutput{}, err
			}
			summary := DaySummary{Day: day, Dead: state.Dead, Confirmed: state.Confirmed, Tasks: state.Tasks, Free: state.Free,
				WorkSessions: state.WorkSessions, Earned: state.Bank.Earned, Spent: state.Bank.Spent}
			if summary.Insight, err = earns.LatestInsight(ctx, "day", day); err != nil {
				return nil, PomodorosOutput{}, err
			}
			output.Days = append(output.Days, summary)
		}
		return nil, output, nil
	})
	mcp.AddTool(server, &mcp.Tool{
		Name: "change_goals",
		Description: "Add or change the owner's goals, including which goals each serves. Goals are the owner's: show the exact change and apply it only after the owner says yes in this conversation. " +
			"Each change is logged with what it replaced and can be reverted with revert_change.",
	}, func(ctx context.Context, _ *mcp.CallToolRequest, input ChangeGoalsInput) (*mcp.CallToolResult, ChangeHabitsOutput, error) {
		logged, _, err := earns.ApplyGoalChanges(ctx, input.Changes, input.Reason)
		if err != nil {
			return nil, ChangeHabitsOutput{}, err
		}
		change, err := changeOutput(logged)
		return nil, ChangeHabitsOutput{Change: change}, err
	})
	mcp.AddTool(server, &mcp.Tool{
		Name: "change_work_tasks",
		Description: "Add or change the owner's tasks (the ones pomodoros work on). Tasks are the owner's: show the exact change and apply it only after the owner says yes in this conversation. " +
			"Each change is logged with what it replaced and can be reverted with revert_change. Lowering a task's minimum is loosening: only with the owner's yes.",
	}, func(ctx context.Context, _ *mcp.CallToolRequest, input ChangeWorkTasksInput) (*mcp.CallToolResult, ChangeHabitsOutput, error) {
		logged, _, err := earns.ApplyWorkTaskChanges(ctx, input.Changes, input.Reason)
		if err != nil {
			return nil, ChangeHabitsOutput{}, err
		}
		change, err := changeOutput(logged)
		return nil, ChangeHabitsOutput{Change: change}, err
	})
	mcp.AddTool(server, &mcp.Tool{
		Name: "set_earn_plan",
		Description: "Save a day's plan: tasks with target minutes, and whether it is a dead day. Plans are the owner's: show the exact plan and save it only after the owner says yes in this conversation. " +
			"A target below a task's minimum is only allowed on a dead day. Logged and revertible.",
	}, func(ctx context.Context, _ *mcp.CallToolRequest, input SetPlanInput) (*mcp.CallToolResult, ChangeHabitsOutput, error) {
		at := now().UTC()
		config, _, err := store.PolicyInForce(ctx, repository)
		if err != nil {
			return nil, ChangeHabitsOutput{}, err
		}
		if _, err := time.Parse("2006-01-02", input.Day); err != nil || input.Day < budget.DayOf(config, at) {
			return nil, ChangeHabitsOutput{}, errors.New("day is today or later, YYYY-MM-DD")
		}
		tasks, err := earns.ListWorkTasks(ctx)
		if err != nil {
			return nil, ChangeHabitsOutput{}, err
		}
		known := map[int64]earn.Task{}
		for _, task := range tasks {
			known[task.ID] = task
		}
		plan := earn.Plan{Day: input.Day, Dead: input.Dead, Items: []earn.PlanItem{}, Source: "assistant"}
		for _, item := range input.Items {
			task, ok := known[item.TaskID]
			if !ok || task.ArchivedAt != nil {
				return nil, ChangeHabitsOutput{}, errors.New("task " + strconv.FormatInt(item.TaskID, 10) + " is not an open task")
			}
			if !input.Dead && item.Minutes < task.MinMinutes {
				return nil, ChangeHabitsOutput{}, errors.New("a target below the task's minimum is only for a dead day")
			}
			plan.Items = append(plan.Items, item)
		}
		if input.Confirm {
			plan.ConfirmedAt = &at
		}
		logged, _, err := earns.SaveEarnPlan(ctx, plan, input.Reason)
		if err != nil {
			return nil, ChangeHabitsOutput{}, err
		}
		change, err := changeOutput(logged)
		return nil, ChangeHabitsOutput{Change: change}, err
	})
	mcp.AddTool(server, &mcp.Tool{
		Name: "save_review_insight",
		Description: "Write an insight the owner reads in the review of a pomodoro session, a day, a week or a month: a few plain sentences on patterns, what helped, what pulled them away, and one suggestion. " +
			"Base it on pomodoros, today, activity_daily and habits. Never scold or shame; never call a run broken; missing data is not inactivity. The newest insight per scope and key is shown.",
	}, func(ctx context.Context, _ *mcp.CallToolRequest, input SaveInsightInput) (*mcp.CallToolResult, store.Insight, error) {
		switch input.Scope {
		case "session", "day", "week", "month":
		default:
			return nil, store.Insight{}, errors.New("scope is session, day, week or month")
		}
		text := strings.TrimSpace(input.Text)
		if text == "" || len([]rune(text)) > 8000 {
			return nil, store.Insight{}, errors.New("text is 1 to 8000 characters")
		}
		key := strings.TrimSpace(input.Key)
		if key == "" || len(key) > 40 {
			return nil, store.Insight{}, errors.New("key names the session, day, week or month")
		}
		saved, err := earns.SaveInsight(ctx, store.Insight{Scope: input.Scope, Key: key, Text: text, Author: "assistant"})
		return nil, saved, err
	})
}
