// Package earn works out an earn day (owner decision 2026-11-29, see
// tasks-and-pomodoro.md): the planned tasks and their levels, the sessions
// and their breaks, the bank of earned distraction minutes, the gate and
// free mode. Everything here is computed from the stored records, so a day
// can be worked out again at any time.
package earn

import (
	"math"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/rimexe0/telemetry/internal/budget"
	"github.com/rimexe0/telemetry/internal/policy"
)

// Task kinds.
const (
	KindOneOff      = "one_off"
	KindRepeating   = "repeating"
	KindProgressing = "progressing"
)

// Session kinds.
const (
	SessionWork   = "work"
	SessionWindow = "window"
	SessionFree   = "free"
)

// Event kinds.
const (
	EventTaskDone   = "task_done"
	EventTaskUndone = "task_undone"
	EventRecovery   = "recovery"
	EventUrgent     = "urgent_break"
)

// Goal is something big the owner wants. Serves lists the goals it serves.
type Goal struct {
	ID         int64      `json:"id"`
	Title      string     `json:"title"`
	Serves     []int64    `json:"serves"`
	Position   int        `json:"position"`
	CreatedAt  time.Time  `json:"created_at"`
	ArchivedAt *time.Time `json:"archived_at,omitempty"`
}

// Task is concrete work that serves a goal. Minutes are per day.
type Task struct {
	ID             int64           `json:"id"`
	Title          string          `json:"title"`
	GoalID         *int64          `json:"goal_id"`
	Kind           string          `json:"kind"`
	Weekdays       budget.Weekdays `json:"weekdays"`
	MinMinutes     int             `json:"min_minutes"`
	MaxMinutes     int             `json:"max_minutes"`
	DefaultMinutes int             `json:"default_minutes"`
	Level2Minutes  *int            `json:"level2_minutes"`
	Level3Minutes  *int            `json:"level3_minutes"`
	Notes          string          `json:"notes"`
	Position       int             `json:"position"`
	CreatedAt      time.Time       `json:"created_at"`
	ArchivedAt     *time.Time      `json:"archived_at,omitempty"`
	// FinishedAt is when a one-off task was finished for good.
	FinishedAt *time.Time `json:"finished_at,omitempty"`
}

// PlanItem is a task in a day's plan with its target minutes.
type PlanItem struct {
	TaskID  int64 `json:"task_id"`
	Minutes int   `json:"minutes"`
}

// Plan is a day's plan. The latest saved one for a day wins.
type Plan struct {
	ID          int64      `json:"id"`
	Day         string     `json:"day"`
	Dead        bool       `json:"dead"`
	Items       []PlanItem `json:"items"`
	ConfirmedAt *time.Time `json:"confirmed_at,omitempty"`
	CreatedAt   time.Time  `json:"created_at"`
	Source      string     `json:"source,omitempty"`
	// Suggested is true for a plan the system made up because none was
	// saved; it is never stored.
	Suggested bool `json:"suggested,omitempty"`
}

// Session is one pomodoro: work on a task, or open distractions.
type Session struct {
	ID        int64     `json:"id"`
	Kind      string    `json:"kind"`
	TaskID    *int64    `json:"task_id,omitempty"`
	Day       string    `json:"day"`
	StartedAt time.Time `json:"started_at"`
	// Minutes is the open length: work minutes (half on a first session),
	// or what a window or free session opens.
	Minutes int  `json:"minutes"`
	Half    bool `json:"half,omitempty"`
	// ExtendedAt is when a half session silently became a full one.
	ExtendedAt *time.Time `json:"extended_at,omitempty"`
	// BreakMinutes is fixed when the session starts.
	BreakMinutes int        `json:"break_minutes"`
	LongBreak    bool       `json:"long_break,omitempty"`
	EndedAt      *time.Time `json:"ended_at,omitempty"`
	EndReason    string     `json:"end_reason,omitempty"`
	UrgentAt     *time.Time `json:"urgent_at,omitempty"`
	// Window sessions: the bank minutes spent, by colour.
	ColorMinutes float64 `json:"color_minutes,omitempty"`
	GrayMinutes  float64 `json:"gray_minutes,omitempty"`
	Grayscale    bool    `json:"grayscale,omitempty"`
	// The wind-down question.
	Answer     string     `json:"answer,omitempty"`
	Note       string     `json:"note,omitempty"`
	AnsweredAt *time.Time `json:"answered_at,omitempty"`
	// BackdatedFrom is the start before the owner moved it back.
	BackdatedFrom *time.Time `json:"backdated_from,omitempty"`
	Source        string     `json:"source,omitempty"`
	CreatedAt     time.Time  `json:"created_at"`
}

// OpenEnd is when the session's open part ends: planned, or when it was
// stopped.
func (s Session) OpenEnd(work int) time.Time {
	minutes := s.Minutes
	if s.Half && s.ExtendedAt != nil {
		minutes = work
	}
	end := s.StartedAt.Add(time.Duration(minutes) * time.Minute)
	if s.EndedAt != nil && s.EndedAt.Before(end) {
		end = *s.EndedAt
	}
	return end
}

// BreakEnd is when the session's break ends: its length after the open part,
// or when it was ended as urgent.
func (s Session) BreakEnd(work int) time.Time {
	end := s.OpenEnd(work).Add(time.Duration(s.BreakMinutes) * time.Minute)
	if s.UrgentAt != nil && s.UrgentAt.Before(end) {
		end = *s.UrgentAt
	}
	return end
}

// Event is a task marked done or undone, a calm thing done on a dead day, or
// a break ended as urgent.
type Event struct {
	ID   int64     `json:"id"`
	Day  string    `json:"day"`
	Kind string    `json:"kind"`
	Ref  string    `json:"ref"`
	At   time.Time `json:"at"`
	Note string    `json:"note,omitempty"`
}

// Inputs is everything a day is worked out from.
type Inputs struct {
	Config      policy.Config
	Day         string
	Goals       []Goal
	Tasks       []Task
	Plan        *Plan
	PrevPlan    *Plan
	Sessions    []Session
	Events      []Event
	Habits      []budget.Habit
	HabitEvents []budget.HabitEvent
}

// TaskState is a planned task's progress today.
type TaskState struct {
	ID          int64      `json:"id"`
	Title       string     `json:"title"`
	GoalID      *int64     `json:"goal_id"`
	Goal        string     `json:"goal,omitempty"`
	Kind        string     `json:"kind"`
	Target      int        `json:"target"`
	Min         int        `json:"min"`
	Max         int        `json:"max"`
	Worked      float64    `json:"worked"`
	Level       int        `json:"level"`
	Levels      [3]int     `json:"levels"`
	NextLevelIn float64    `json:"next_level_in"`
	Done        bool       `json:"done"`
	DoneAt      *time.Time `json:"done_at,omitempty"`
	Marked      bool       `json:"marked,omitempty"`
	Started     bool       `json:"started"`
	Sessions    int        `json:"sessions"`
}

// Gate says whether windows may open.
type Gate struct {
	Met   bool     `json:"met"`
	Needs []string `json:"needs"`
}

// Credit is minutes put in the bank.
type Credit struct {
	At        time.Time  `json:"at"`
	Minutes   float64    `json:"minutes"`
	Grayscale bool       `json:"grayscale"`
	Expires   *time.Time `json:"expires,omitempty"`
	Reason    string     `json:"reason"`
}

// Bank is what is earned and not spent.
type Bank struct {
	Minutes          float64  `json:"minutes"`
	GrayscaleMinutes float64  `json:"grayscale_minutes"`
	Earned           float64  `json:"earned"`
	Spent            float64  `json:"spent"`
	Credits          []Credit `json:"credits"`
	// Expires lists minutes that go at a time if not spent.
	Expires []Credit `json:"expires"`
}

// SessionState is the running (or last) session as devices need it.
type SessionState struct {
	Session
	Task     string    `json:"task,omitempty"`
	Phase    string    `json:"phase"`
	PhaseEnd time.Time `json:"phase_end"`
	WorkEnd  time.Time `json:"work_end"`
	BreakEnd time.Time `json:"break_end"`
	Number   int       `json:"number"`
	WindDown time.Time `json:"wind_down"`
	// Drops colour the break screen: one per stretch of the pomodoro (about
	// three minutes), "task", "other", "distraction" or "none" for what
	// most of it was spent on. Filled in by the server for work sessions.
	Drops []string `json:"drops,omitempty"`
}

// Calm is a dead-day calm thing.
type Calm struct {
	Item string `json:"item"`
	Done bool   `json:"done"`
}

// State is the earn day.
type State struct {
	Enabled   bool          `json:"enabled"`
	Day       string        `json:"day"`
	DayStart  time.Time     `json:"day_start"`
	DayEnd    time.Time     `json:"day_end"`
	Dead      bool          `json:"dead"`
	Confirmed bool          `json:"confirmed"`
	Suggested bool          `json:"suggested"`
	Tasks     []TaskState   `json:"tasks"`
	Gate      Gate          `json:"gate"`
	Bank      Bank          `json:"bank"`
	Free      bool          `json:"free"`
	Session   *SessionState `json:"session"`
	// Question is the work session whose question waits for an answer.
	Question *Question   `json:"question"`
	Recovery []Calm      `json:"recovery"`
	Settings policy.Earn `json:"settings"`
	Plan     Plan        `json:"plan"`
	// WorkSessions counts today's work sessions, for long breaks.
	WorkSessions int `json:"work_sessions"`
	// CanOpen says whether a window session can start now, and why not.
	CanOpen    bool             `json:"can_open"`
	OpenReason string           `json:"open_reason,omitempty"`
	Fact       *policy.EarnFact `json:"-"`
}

// Question is the wind-down question of a work session.
type Question struct {
	SessionID int64     `json:"session_id"`
	TaskID    *int64    `json:"task_id,omitempty"`
	Task      string    `json:"task"`
	From      time.Time `json:"from"`
	To        time.Time `json:"to"`
	// Insights is filled in by the server from the activity records.
	Insights any `json:"insights,omitempty"`
}

func round1(value float64) float64 { return math.Round(value*10) / 10 }

// Levels are the worked minutes at which a task reaches each level.
func Levels(task Task, target int, settings policy.Earn) [3]int {
	l1 := max(1, settings.WorkMinutes/2)
	l3 := max(target, 1)
	if task.Level3Minutes != nil && *task.Level3Minutes > 0 {
		l3 = *task.Level3Minutes
	}
	l2 := max(l3/2, l1+1)
	if task.Level2Minutes != nil && *task.Level2Minutes > 0 {
		l2 = *task.Level2Minutes
	}
	l2 = max(l2, l1+1)
	l3 = max(l3, l2+1)
	return [3]int{l1, l2, l3}
}

// DefaultMinutes is a task's day target when the plan does not say.
func DefaultMinutes(task Task, settings policy.Earn) int {
	switch {
	case task.DefaultMinutes > 0:
		return task.DefaultMinutes
	case task.MaxMinutes > 0 && task.MinMinutes > 0:
		return (task.MinMinutes + task.MaxMinutes) / 2
	case task.MaxMinutes > 0:
		return task.MaxMinutes
	}
	return settings.WorkMinutes * 2
}

// clampTarget keeps a target inside the task's range; the minimum is only
// for a dead day.
func clampTarget(task Task, minutes int, dead bool) int {
	low := task.MinMinutes
	if dead && low > 0 {
		return low
	}
	if minutes < low {
		minutes = low
	}
	if task.MaxMinutes > 0 && minutes > task.MaxMinutes {
		minutes = task.MaxMinutes
	}
	return max(minutes, 1)
}

func dayWeekday(day string) time.Weekday {
	date, _ := time.Parse("2006-01-02", day)
	return date.Weekday()
}

// SuggestPlan makes a plan for a day with none saved: repeating tasks of the
// weekday, progressing tasks, and open one-off tasks, each at the target the
// day before had or its default.
func SuggestPlan(tasks []Task, day string, prev *Plan, settings policy.Earn, end time.Time) Plan {
	before := map[int64]int{}
	if prev != nil {
		for _, item := range prev.Items {
			before[item.TaskID] = item.Minutes
		}
	}
	plan := Plan{Day: day, Items: []PlanItem{}, Suggested: true}
	weekday := dayWeekday(day)
	for _, task := range ordered(tasks) {
		if task.ArchivedAt != nil || !task.CreatedAt.Before(end) {
			continue
		}
		switch task.Kind {
		case KindRepeating:
			if !task.Weekdays.Has(weekday) {
				continue
			}
		case KindOneOff:
			if task.FinishedAt != nil {
				continue
			}
		}
		minutes := DefaultMinutes(task, settings)
		if previous, ok := before[task.ID]; ok && previous > 0 {
			minutes = previous
		}
		plan.Items = append(plan.Items, PlanItem{TaskID: task.ID, Minutes: clampTarget(task, minutes, false)})
	}
	return plan
}

func ordered(tasks []Task) []Task {
	result := append([]Task{}, tasks...)
	sort.SliceStable(result, func(i, j int) bool {
		if result[i].Position != result[j].Position {
			return result[i].Position < result[j].Position
		}
		return result[i].ID < result[j].ID
	})
	return result
}

// workedBy returns the minutes worked on a task in sessions up to at, and
// the instant each total minute count was reached (for level times).
func workedBy(sessions []Session, taskID int64, work int, at time.Time) (float64, func(minutes float64) *time.Time) {
	type span struct{ from, to time.Time }
	spans := []span{}
	for _, session := range sessions {
		if session.Kind != SessionWork || session.TaskID == nil || *session.TaskID != taskID || !session.StartedAt.Before(at) {
			continue
		}
		end := session.OpenEnd(work)
		if end.After(at) {
			end = at
		}
		if end.After(session.StartedAt) {
			spans = append(spans, span{session.StartedAt, end})
		}
	}
	sort.Slice(spans, func(i, j int) bool { return spans[i].from.Before(spans[j].from) })
	total := 0.0
	for _, s := range spans {
		total += s.to.Sub(s.from).Minutes()
	}
	reached := func(minutes float64) *time.Time {
		sum := 0.0
		for _, s := range spans {
			length := s.to.Sub(s.from).Minutes()
			if sum+length >= minutes {
				t := s.from.Add(time.Duration((minutes - sum) * float64(time.Minute)))
				return &t
			}
			sum += length
		}
		return nil
	}
	return total, reached
}

// habitDone is when each habit was done on the day (its last tick, while the
// last event is a tick).
func habitDone(events []budget.HabitEvent, day string, at time.Time) map[int64]time.Time {
	list := []budget.HabitEvent{}
	for _, event := range events {
		if event.Day == day && !event.At.After(at) {
			list = append(list, event)
		}
	}
	sort.SliceStable(list, func(i, j int) bool {
		if !list[i].At.Equal(list[j].At) {
			return list[i].At.Before(list[j].At)
		}
		return list[i].ID < list[j].ID
	})
	done := map[int64]time.Time{}
	for _, event := range list {
		if event.Action == budget.ActionTick {
			done[event.HabitID] = event.At
		} else {
			delete(done, event.HabitID)
		}
	}
	return done
}

// clockOn is a local HH:MM on a day, after the day's start.
func clockOn(config policy.Config, day, clock string) (time.Time, bool) {
	location, err := time.LoadLocation(config.Timezone)
	if err != nil {
		location = time.UTC
	}
	at, err := time.ParseInLocation("2006-01-02 15:04", day+" "+clock, location)
	if err != nil {
		return time.Time{}, false
	}
	if start := budget.DayStart(config, day); at.Before(start) {
		at = at.AddDate(0, 0, 1)
	}
	return at.UTC(), true
}

// Compute works out the day at an instant.
func Compute(in Inputs, at time.Time) State {
	config := in.Config
	settings := config.EarnAt(at).Filled()
	start, end := budget.DayStart(config, in.Day), budget.DayEnd(config, in.Day)
	if bedtime, ok := budget.BedtimeStart(config, in.Day); ok && bedtime.Before(end) {
		end = bedtime
	}
	state := State{Enabled: settings.Enabled, Day: in.Day, DayStart: start, DayEnd: end, Settings: settings,
		Tasks: []TaskState{}, Recovery: []Calm{}, Gate: Gate{Needs: []string{}}}
	state.Bank.Credits, state.Bank.Expires = []Credit{}, []Credit{}
	plan := in.Plan
	if plan == nil {
		suggested := SuggestPlan(in.Tasks, in.Day, in.PrevPlan, settings, end)
		plan = &suggested
	}
	state.Plan = *plan
	state.Dead, state.Confirmed, state.Suggested = plan.Dead, plan.ConfirmedAt != nil, plan.Suggested
	tasks := map[int64]Task{}
	for _, task := range in.Tasks {
		tasks[task.ID] = task
	}
	goals := map[int64]Goal{}
	for _, goal := range in.Goals {
		goals[goal.ID] = goal
	}
	sessions := []Session{}
	for _, session := range in.Sessions {
		if session.Day == in.Day {
			sessions = append(sessions, session)
		}
	}
	sort.Slice(sessions, func(i, j int) bool { return sessions[i].StartedAt.Before(sessions[j].StartedAt) })
	work := settings.WorkMinutes
	gray := state.Dead
	addCredit := func(c Credit) {
		if c.Minutes <= 0 {
			return
		}
		if gray {
			c.Grayscale = true
		}
		state.Bank.Credits = append(state.Bank.Credits, c)
	}

	// Task done marks: the last of done/undone wins.
	marked := map[int64]time.Time{}
	recoveryDone := map[string]time.Time{}
	urgent := 0
	evs := append([]Event{}, in.Events...)
	sort.SliceStable(evs, func(i, j int) bool { return evs[i].At.Before(evs[j].At) })
	for _, event := range evs {
		if event.Day != in.Day || event.At.After(at) {
			continue
		}
		id, _ := strconv.ParseInt(event.Ref, 10, 64)
		switch event.Kind {
		case EventTaskDone:
			marked[id] = event.At
		case EventTaskUndone:
			delete(marked, id)
		case EventRecovery:
			if _, ok := recoveryDone[strings.ToLower(event.Ref)]; !ok {
				recoveryDone[strings.ToLower(event.Ref)] = event.At
			}
		case EventUrgent:
			urgent++
		}
	}

	taskDone := map[int64]time.Time{}
	allDone := len(plan.Items) > 0
	for _, item := range plan.Items {
		task, ok := tasks[item.TaskID]
		if !ok {
			continue
		}
		target := clampTarget(task, item.Minutes, plan.Dead)
		levels := Levels(task, target, settings)
		worked, reached := workedBy(sessions, task.ID, work, at)
		ts := TaskState{ID: task.ID, Title: task.Title, GoalID: task.GoalID, Kind: task.Kind, Target: target,
			Min: task.MinMinutes, Max: task.MaxMinutes, Worked: round1(worked), Levels: levels}
		if task.GoalID != nil {
			ts.Goal = goals[*task.GoalID].Title
		}
		for _, session := range sessions {
			if session.Kind == SessionWork && session.TaskID != nil && *session.TaskID == task.ID && !session.StartedAt.After(at) {
				ts.Sessions++
				ts.Started = true
			}
		}
		for level, minutes := range levels {
			when := reached(float64(minutes))
			if when == nil {
				ts.NextLevelIn = round1(float64(minutes) - worked)
				break
			}
			ts.Level = level + 1
			addCredit(Credit{At: *when, Minutes: float64(settings.WindowMinutes) / 3, Reason: task.Title + " level " + strconv.Itoa(level+1)})
			if level == 2 {
				ts.Done, ts.DoneAt = true, when
			}
		}
		if markAt, ok := marked[task.ID]; ok {
			// Marking done counts as level 3; the levels not reached by
			// working are credited when it was marked.
			for level := ts.Level; level < 3; level++ {
				addCredit(Credit{At: markAt, Minutes: float64(settings.WindowMinutes) / 3, Reason: task.Title + " level " + strconv.Itoa(level+1)})
			}
			if !ts.Done {
				ts.Level, ts.Done, ts.DoneAt, ts.Marked, ts.NextLevelIn = 3, true, &markAt, true, 0
			}
		}
		if ts.Done {
			taskDone[task.ID] = *ts.DoneAt
		} else {
			allDone = false
		}
		state.Tasks = append(state.Tasks, ts)
	}

	// Habits and groups done today.
	habitsDone := habitDone(in.HabitEvents, in.Day, at)
	weekday := dayWeekday(in.Day)
	groups := map[string][]budget.Habit{}
	for _, habit := range in.Habits {
		if habit.Group == "" || habit.ArchivedAt != nil || !habit.Weekdays.Has(weekday) || !habit.CreatedAt.Before(end) {
			continue
		}
		groups[strings.ToLower(habit.Group)] = append(groups[strings.ToLower(habit.Group)], habit)
	}
	habitNames := map[int64]string{}
	for _, habit := range in.Habits {
		habitNames[habit.ID] = habit.Name
	}
	itemDone := func(item policy.EarnItem) (time.Time, bool, string) {
		switch item.Kind {
		case policy.EarnItemHabit:
			id, _ := strconv.ParseInt(item.ID, 10, 64)
			when, ok := habitsDone[id]
			return when, ok, habitNames[id]
		case policy.EarnItemGroup:
			members := groups[strings.ToLower(item.ID)]
			if len(members) == 0 {
				return time.Time{}, false, item.ID
			}
			last := time.Time{}
			for _, habit := range members {
				when, ok := habitsDone[habit.ID]
				if !ok {
					return time.Time{}, false, item.ID
				}
				if when.After(last) {
					last = when
				}
			}
			return last, true, item.ID
		case policy.EarnItemTask:
			id, _ := strconv.ParseInt(item.ID, 10, 64)
			when, ok := taskDone[id]
			return when, ok, tasks[id].Title
		}
		return time.Time{}, false, item.ID
	}

	// Unlock rules.
	if !state.Dead {
		for _, rule := range settings.Rules {
			when, done, name := itemDone(rule.Item)
			if !done {
				continue
			}
			credit := Credit{At: when, Minutes: float64(rule.Minutes), Grayscale: rule.Grayscale, Reason: name}
			if rule.Until != "" {
				if expires, ok := clockOn(config, in.Day, rule.Until); ok {
					if !when.Before(expires) {
						continue
					}
					credit.Expires = &expires
				}
			}
			addCredit(credit)
		}
	}

	// Calm things on a dead day.
	for _, item := range settings.Recovery {
		when, done := recoveryDone[strings.ToLower(item)]
		state.Recovery = append(state.Recovery, Calm{Item: item, Done: done})
		if done && state.Dead {
			addCredit(Credit{At: when, Minutes: float64(settings.RecoveryMinutes), Grayscale: true, Reason: item})
		}
	}

	// The gate.
	switch {
	case state.Dead:
		state.Gate.Met = len(recoveryDone) > 0
		if !state.Gate.Met {
			state.Gate.Needs = append(state.Gate.Needs, "one calm thing")
		}
	case len(settings.Required) == 0:
		state.Gate.Met = len(habitsDone) > 0
		if !state.Gate.Met {
			state.Gate.Needs = append(state.Gate.Needs, "any one habit")
		}
	default:
		state.Gate.Met = true
		for _, item := range settings.Required {
			if _, done, name := itemDone(item); !done {
				state.Gate.Met = false
				if name == "" {
					name = item.ID
				}
				state.Gate.Needs = append(state.Gate.Needs, name)
			}
		}
	}
	state.Free = allDone && !state.Dead

	// The bank: credits minus window sessions, soonest-expiring first.
	type pot struct {
		left    float64
		gray    bool
		expires *time.Time
		at      time.Time
	}
	pots := []*pot{}
	for _, credit := range state.Bank.Credits {
		pots = append(pots, &pot{left: credit.Minutes, gray: credit.Grayscale, expires: credit.Expires, at: credit.At})
		state.Bank.Earned += credit.Minutes
	}
	sort.SliceStable(pots, func(i, j int) bool {
		a, b := pots[i].expires, pots[j].expires
		switch {
		case a != nil && b != nil:
			return a.Before(*b)
		case a != nil:
			return true
		}
		return false
	})
	spend := func(amount float64, grayOnly bool, when time.Time) {
		for _, p := range pots {
			if amount <= 0 {
				return
			}
			if p.gray != grayOnly || p.at.After(when) || (p.expires != nil && !when.Before(*p.expires)) {
				continue
			}
			take := math.Min(p.left, amount)
			p.left -= take
			amount -= take
		}
	}
	for _, session := range sessions {
		if session.Kind != SessionWindow || session.StartedAt.After(at) {
			continue
		}
		spend(session.ColorMinutes, false, session.StartedAt)
		spend(session.GrayMinutes, true, session.StartedAt)
		state.Bank.Spent += session.ColorMinutes + session.GrayMinutes
	}
	for _, p := range pots {
		if p.left <= 0.001 || p.at.After(at) || (p.expires != nil && !at.Before(*p.expires)) {
			continue
		}
		if p.gray {
			state.Bank.GrayscaleMinutes += p.left
		} else {
			state.Bank.Minutes += p.left
		}
		if p.expires != nil {
			state.Bank.Expires = append(state.Bank.Expires, Credit{Minutes: round1(p.left), Grayscale: p.gray, Expires: p.expires})
		}
	}
	state.Bank.Minutes, state.Bank.GrayscaleMinutes = round1(state.Bank.Minutes), round1(state.Bank.GrayscaleMinutes)
	state.Bank.Earned, state.Bank.Spent = round1(state.Bank.Earned), round1(state.Bank.Spent)

	// Sessions: the running one, the question, and the phases.
	number := 0
	var current *SessionState
	for _, session := range sessions {
		if session.StartedAt.After(at) {
			continue
		}
		if session.Kind == SessionWork {
			number++
		}
		openEnd, breakEnd := session.OpenEnd(work), session.BreakEnd(work)
		if !at.Before(breakEnd) {
			continue
		}
		s := SessionState{Session: session, WorkEnd: openEnd, BreakEnd: breakEnd, Number: number}
		if session.TaskID != nil {
			s.Task = tasks[*session.TaskID].Title
		}
		windDown := openEnd.Add(-time.Duration(settings.WindDownMinutes) * time.Minute)
		if session.Kind != SessionWork || (session.Half && session.ExtendedAt == nil) || session.EndedAt != nil {
			windDown = openEnd
		}
		s.WindDown = windDown
		switch {
		case at.Before(windDown):
			s.Phase, s.PhaseEnd = session.Kind, windDown
			if session.Kind != SessionWork {
				s.Phase = "open"
			}
		case at.Before(openEnd):
			s.Phase, s.PhaseEnd = policy.EarnWindDown, openEnd
		default:
			s.Phase, s.PhaseEnd = policy.EarnBreak, breakEnd
		}
		copy := s
		current = &copy
	}
	state.WorkSessions = number
	state.Session = current

	// The question: the running session's in its wind-down, else the last
	// work session today not answered (shown outside breaks).
	for i := len(sessions) - 1; i >= 0; i-- {
		session := sessions[i]
		if session.Kind != SessionWork || session.Answer != "" || session.StartedAt.After(at) {
			continue
		}
		openEnd := session.OpenEnd(work)
		running := current != nil && current.ID == session.ID
		if running && current.Phase == policy.EarnWork {
			continue
		}
		if openEnd.Sub(session.StartedAt) < 3*time.Minute {
			continue
		}
		q := &Question{SessionID: session.ID, TaskID: session.TaskID, From: session.StartedAt, To: openEnd}
		if session.TaskID != nil {
			q.Task = tasks[*session.TaskID].Title
		}
		state.Question = q
		break
	}

	// Can a window open now?
	switch {
	case !settings.Enabled:
		state.OpenReason = "Earning is off."
	case current != nil && current.Phase == policy.EarnBreak:
		state.OpenReason = "Breaks are for rest."
	case current != nil:
		state.OpenReason = "A session is running."
	case state.Free:
		state.OpenReason = "Everything is done: distractions are free."
	case !state.Gate.Met:
		state.OpenReason = "First: " + strings.Join(state.Gate.Needs, ", ") + "."
	case state.Bank.Minutes+state.Bank.GrayscaleMinutes < 1:
		state.OpenReason = "Nothing earned yet."
	case !at.Before(end):
		state.OpenReason = "The day is over."
	default:
		state.CanOpen = true
	}
	_ = urgent

	state.Fact = fact(state, settings, tasks, at)
	return state
}

// focusTask reports whether a task in the plan was started and is not done.
func focusTask(state State) bool {
	for _, task := range state.Tasks {
		if task.Started && !task.Done {
			return true
		}
	}
	return false
}

// fact is what the policy decision needs.
func fact(state State, settings policy.Earn, tasks map[int64]Task, at time.Time) *policy.EarnFact {
	f := &policy.EarnFact{After: policy.EarnClosed, DayEnd: state.DayEnd}
	focus := focusTask(state)
	if s := state.Session; s != nil {
		title := s.Task
		gray := s.Grayscale || state.Dead
		if s.Kind == SessionWork {
			if s.WindDown.After(s.StartedAt) {
				f.Phases = append(f.Phases, policy.EarnPhase{From: s.StartedAt, To: s.WindDown, Kind: policy.EarnWork, Title: title, Focus: true})
			}
			if s.WorkEnd.After(s.WindDown) {
				f.Phases = append(f.Phases, policy.EarnPhase{From: s.WindDown, To: s.WorkEnd, Kind: policy.EarnWindDown, Title: title, Focus: true})
			}
		} else if s.WorkEnd.After(s.StartedAt) {
			f.Phases = append(f.Phases, policy.EarnPhase{From: s.StartedAt, To: s.WorkEnd, Kind: policy.EarnOpen, Grayscale: gray})
		}
		if s.BreakEnd.After(s.WorkEnd) {
			breakFocus := focus
			if s.Kind == SessionWork && s.TaskID != nil {
				for _, task := range state.Tasks {
					if task.ID == *s.TaskID && !task.Done {
						breakFocus = true
					}
				}
			}
			f.Phases = append(f.Phases, policy.EarnPhase{From: s.WorkEnd, To: s.BreakEnd, Kind: policy.EarnBreak, Focus: breakFocus})
		}
	}
	switch {
	case state.Free:
		f.After = policy.EarnFree
		f.AfterGrayscale = state.Dead
	default:
		f.AfterFocus = focus
		switch {
		case !state.Gate.Met:
			f.AfterReason = "Distractions are closed. First: " + strings.Join(state.Gate.Needs, ", ") + "."
		case state.Bank.Minutes+state.Bank.GrayscaleMinutes >= 1:
			f.AfterReason = "Distractions are closed. You have earned time; open it when you want."
		default:
			f.AfterReason = "Distractions are closed. Work on today's tasks to earn time."
		}
	}
	return f
}

// Start errors.
var (
	ErrInBreak    = errorString("breaks are for rest: nothing starts until the break ends")
	ErrRunning    = errorString("a session is already running")
	ErrNoTask     = errorString("a work session needs a task in today's plan")
	ErrCannotOpen = errorString("distractions cannot open now")
	ErrNotFree    = errorString("free sessions start once everything planned is done")
	ErrDayOver    = errorString("the day is over")
)

type errorString string

func (e errorString) Error() string { return string(e) }

// NewSession checks that a session may start now and fills in its lengths.
// The caller stores it.
func NewSession(state State, kind string, taskID *int64, now time.Time) (Session, error) {
	settings := state.Settings
	if s := state.Session; s != nil {
		if s.Phase == policy.EarnBreak {
			return Session{}, ErrInBreak
		}
		return Session{}, ErrRunning
	}
	if !now.Before(state.DayEnd) {
		return Session{}, ErrDayOver
	}
	session := Session{Kind: kind, Day: state.Day, StartedAt: now.UTC(), BreakMinutes: settings.FreeBreakMinutes}
	switch kind {
	case SessionWork:
		var task *TaskState
		for i := range state.Tasks {
			if taskID != nil && state.Tasks[i].ID == *taskID {
				task = &state.Tasks[i]
			}
		}
		if task == nil {
			return Session{}, ErrNoTask
		}
		session.TaskID = taskID
		session.Minutes = settings.WorkMinutes
		if task.Sessions == 0 {
			// Starting is the win: the first one is shown as half a pomodoro
			// and quietly becomes a full one when the owner keeps going.
			session.Half, session.Minutes = true, max(1, settings.WorkMinutes/2)
		}
		session.BreakMinutes = settings.BreakMinutes
		if (state.WorkSessions+1)%settings.LongBreakEvery == 0 {
			session.BreakMinutes, session.LongBreak = settings.LongBreakMinutes, true
		}
	case SessionWindow:
		if !state.CanOpen {
			return Session{}, ErrCannotOpen
		}
		available := state.Bank.Minutes + state.Bank.GrayscaleMinutes
		length := math.Min(available, float64(settings.WindowMinutes))
		color := math.Min(state.Bank.Minutes, length)
		session.ColorMinutes, session.GrayMinutes = round1(color), round1(length-color)
		session.Grayscale = session.GrayMinutes > 0 || state.Dead
		session.Minutes = max(1, int(math.Floor(length)))
	case SessionFree:
		if !state.Free {
			return Session{}, ErrNotFree
		}
		session.Minutes = settings.FreeMinutes
	default:
		return Session{}, errorString("unknown session kind")
	}
	// A session never runs past the day's end (bedtime).
	if end := session.StartedAt.Add(time.Duration(session.Minutes) * time.Minute); end.After(state.DayEnd) {
		session.Minutes = max(1, int(state.DayEnd.Sub(session.StartedAt).Minutes()))
	}
	return session, nil
}

// BackdateLimit is the earliest a session may be moved back to: at most an
// hour, never into the previous session or its break, never before the day.
func BackdateLimit(state State, sessions []Session, session Session) time.Time {
	limit := session.StartedAt.Add(-time.Hour)
	if limit.Before(state.DayStart) {
		limit = state.DayStart
	}
	work := state.Settings.WorkMinutes
	for _, other := range sessions {
		if other.ID == session.ID || !other.StartedAt.Before(session.StartedAt) {
			continue
		}
		if end := other.BreakEnd(work); end.After(limit) {
			limit = end
		}
	}
	return limit
}
