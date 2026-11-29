package httpapi

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"math"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/rimexe0/telemetry/internal/activity"
	"github.com/rimexe0/telemetry/internal/budget"
	"github.com/rimexe0/telemetry/internal/earn"
	"github.com/rimexe0/telemetry/internal/policy"
	"github.com/rimexe0/telemetry/internal/store"
)

// Goals, tasks, pomodoros and earned distractions (owner decision
// 2026-11-29, tasks-and-pomodoro.md).

const earnCacheFor = 20 * time.Second

type earnCache struct {
	mu       sync.Mutex
	loadedAt time.Time
	version  int64
	day      string
	inputs   earn.Inputs
}

func (s *Server) earnStore() (store.EarnStore, bool) {
	earns, ok := s.repository.(store.EarnStore)
	return earns, ok
}

func (s *Server) forgetEarn() {
	s.earn.mu.Lock()
	s.earn.loadedAt = time.Time{}
	s.earn.mu.Unlock()
}

// earnInputs reads a day's records, reusing them briefly for today.
func (s *Server) earnInputs(ctx context.Context, config policy.Config, version int64, day string, now time.Time) (earn.Inputs, error) {
	budgets, ok := s.budgetStore()
	earns, ok2 := s.earnStore()
	if !ok || !ok2 {
		return earn.Inputs{Config: config, Day: day}, nil
	}
	if day != budget.DayOf(config, now) {
		return store.LoadEarnInputs(ctx, budgets, earns, config, day)
	}
	s.earn.mu.Lock()
	defer s.earn.mu.Unlock()
	cache := &s.earn
	if cache.loadedAt.IsZero() || now.Sub(cache.loadedAt) > earnCacheFor || cache.loadedAt.Sub(now) > 5*time.Second || cache.version != version || cache.day != day {
		inputs, err := store.LoadEarnInputs(ctx, budgets, earns, config, day)
		if err != nil {
			return earn.Inputs{}, err
		}
		cache.inputs, cache.loadedAt, cache.version, cache.day = inputs, now, version, day
	}
	inputs := cache.inputs
	inputs.Config = config
	return inputs, nil
}

// earnState is the earn day at now for the policy in force (labels merged).
func (s *Server) earnState(ctx context.Context, config policy.Config, version int64, day string, now time.Time) (earn.State, error) {
	inputs, err := s.earnInputs(ctx, config, version, day, now)
	if err != nil {
		return earn.State{}, err
	}
	return earn.Compute(inputs, now), nil
}

// earnToday reads the policy and today's earn state.
func (s *Server) earnToday(ctx context.Context, now time.Time) (policy.Config, int64, earn.State, error) {
	config, version, err := store.PolicyInForce(ctx, s.repository)
	if err != nil {
		return config, 0, earn.State{}, err
	}
	state, err := s.earnState(ctx, config, version, budget.DayOf(config, now), now)
	return config, version, state, err
}

// earnPrint is the part of the state devices act on, without what moves
// with every minute.
func earnPrint(state earn.State) any {
	if !state.Enabled {
		return nil
	}
	tasks := []any{}
	for _, task := range state.Tasks {
		tasks = append(tasks, []any{task.ID, task.Level, task.Done, task.Started, task.Target, task.Sessions})
	}
	part := map[string]any{"day": state.Day, "dead": state.Dead, "confirmed": state.Confirmed, "tasks": tasks, "gate": state.Gate,
		"bank": math.Floor(state.Bank.Minutes + state.Bank.GrayscaleMinutes), "free": state.Free, "recovery": state.Recovery,
		"can_open": state.CanOpen, "settings": state.Settings}
	if session := state.Session; session != nil {
		part["session"] = []any{session.ID, session.Phase, session.PhaseEnd, session.ExtendedAt != nil, session.Answer}
	}
	if q := state.Question; q != nil {
		part["question"] = q.SessionID
	}
	return part
}

// sessionInsights is what a session's records show: minutes per app, site
// and thread, the share on the task's learned targets, the distraction time
// that was covered, and the biggest thing that is not a known target.
type sessionInsights struct {
	Seen        []seenItem `json:"seen"`
	Minutes     float64    `json:"minutes"`
	OnTask      float64    `json:"on_task_share"`
	Distraction float64    `json:"distraction_minutes"`
	RabbitHole  *seenItem  `json:"rabbit_hole,omitempty"`
	Missing     bool       `json:"missing,omitempty"`
}

type seenItem struct {
	Kind    string  `json:"kind"`
	Name    string  `json:"name"`
	Minutes float64 `json:"minutes"`
	Device  string  `json:"device"`
	Known   bool    `json:"known"`
	Label   string  `json:"label,omitempty"`
}

func (s *Server) insightsFor(ctx context.Context, session earn.Session, work int, now time.Time) (sessionInsights, error) {
	from, to := session.StartedAt, session.OpenEnd(work)
	if to.After(now) {
		to = now
	}
	result := sessionInsights{Seen: []seenItem{}}
	if !to.After(from) {
		return result, nil
	}
	records, _, err := s.repository.ActivityRecords(ctx, from.Add(-30*time.Minute), to)
	if err != nil {
		return result, err
	}
	labels, err := s.repository.ListActivityLabels(ctx)
	if err != nil {
		return result, err
	}
	summary := store.LabelsForSummary(labels)
	known := map[string]bool{}
	if earns, ok := s.earnStore(); ok && session.TaskID != nil {
		targets, err := earns.TaskTargets(ctx)
		if err != nil {
			return result, err
		}
		for _, target := range targets {
			if target.TaskID == *session.TaskID {
				known[target.Kind+":"+strings.ToLower(target.Value)] = true
			}
		}
	}
	built := activity.Build(records, from, to)
	items := map[string]*seenItem{}
	for _, segment := range built.Segments {
		start, end := segment.Start, segment.End
		if start.Before(from) {
			start = from
		}
		if end.After(to) {
			end = to
		}
		minutes := end.Sub(start).Minutes()
		if minutes <= 0 {
			continue
		}
		kind, name := "app", segment.App
		if segment.Domain != "" {
			kind, name = "site", segment.Domain
		}
		label := activity.LabelFor(summary, segment)
		key := kind + ":" + strings.ToLower(name)
		item := items[key]
		if item == nil {
			item = &seenItem{Kind: kind, Name: name, Device: segment.Device, Known: known[key], Label: label}
			items[key] = item
		}
		item.Minutes += minutes
		result.Minutes += minutes
		if label == "distraction" {
			result.Distraction += minutes
		}
	}
	onTask := 0.0
	for _, item := range items {
		item.Minutes = math.Round(item.Minutes*10) / 10
		result.Seen = append(result.Seen, *item)
		if item.Known {
			onTask += item.Minutes
		}
	}
	sort.Slice(result.Seen, func(i, j int) bool { return result.Seen[i].Minutes > result.Seen[j].Minutes })
	if len(result.Seen) > 12 {
		result.Seen = result.Seen[:12]
	}
	if result.Minutes > 0 {
		result.OnTask = math.Round(onTask/result.Minutes*100) / 100
	}
	if len(known) > 0 {
		for _, item := range result.Seen {
			if !item.Known && item.Label != "distraction" && item.Minutes >= 5 {
				rabbit := item
				result.RabbitHole = &rabbit
				break
			}
		}
	}
	result.Minutes = math.Round(result.Minutes*10) / 10
	result.Distraction = math.Round(result.Distraction*10) / 10
	result.Missing = len(built.Segments) == 0
	return result, nil
}

// earnBody is the state with the pending question's insights filled in.
func (s *Server) earnBody(ctx context.Context, state earn.State, now time.Time) (earn.State, error) {
	if q := state.Question; q != nil {
		earns, ok := s.earnStore()
		if ok {
			session, err := earns.Pomodoro(ctx, q.SessionID)
			if err != nil {
				return state, err
			}
			insights, err := s.insightsFor(ctx, session, state.Settings.WorkMinutes, now)
			if err != nil {
				return state, err
			}
			copy := *q
			copy.Insights = insights
			state.Question = &copy
		}
	}
	if cur := state.Session; cur != nil && cur.Kind == earn.SessionWork && (cur.Phase == policy.EarnBreak || cur.Phase == policy.EarnWindDown) {
		drops, err := s.sessionDrops(ctx, cur.Session, state.Settings.WorkMinutes, now)
		if err != nil {
			return state, err
		}
		copy := *cur
		copy.Drops = drops
		state.Session = &copy
	}
	return state, nil
}

// dropMinutes is the stretch of a pomodoro one drop on the break screen
// stands for.
const dropMinutes = 3

// sessionDrops says, for each stretch of a work session, what most of it
// was spent on: the task's own apps and sites, something else, a
// distraction, or nothing recorded.
func (s *Server) sessionDrops(ctx context.Context, session earn.Session, work int, now time.Time) ([]string, error) {
	from, to := session.StartedAt, session.OpenEnd(work)
	if to.After(now) {
		to = now
	}
	if !to.After(from) {
		return nil, nil
	}
	records, _, err := s.repository.ActivityRecords(ctx, from.Add(-30*time.Minute), to)
	if err != nil {
		return nil, err
	}
	labels, err := s.repository.ListActivityLabels(ctx)
	if err != nil {
		return nil, err
	}
	summary := store.LabelsForSummary(labels)
	known := map[string]bool{}
	if earns, ok := s.earnStore(); ok && session.TaskID != nil {
		targets, err := earns.TaskTargets(ctx)
		if err != nil {
			return nil, err
		}
		for _, target := range targets {
			if target.TaskID == *session.TaskID {
				known[target.Kind+":"+strings.ToLower(target.Value)] = true
			}
		}
	}
	stretch := time.Duration(dropMinutes) * time.Minute
	count := int((to.Sub(from) + stretch - 1) / stretch)
	totals := make([]map[string]float64, count)
	for i := range totals {
		totals[i] = map[string]float64{}
	}
	for _, segment := range activity.Build(records, from, to).Segments {
		kind, key := "other", "app:"+strings.ToLower(segment.App)
		if segment.Domain != "" {
			key = "site:" + strings.ToLower(segment.Domain)
		}
		switch {
		case activity.LabelFor(summary, segment) == "distraction":
			kind = "distraction"
		case known[key]:
			kind = "task"
		}
		for i := 0; i < count; i++ {
			a, b := from.Add(time.Duration(i)*stretch), from.Add(time.Duration(i+1)*stretch)
			if segment.Start.After(a) {
				a = segment.Start
			}
			if segment.End.Before(b) {
				b = segment.End
			}
			if b.After(a) {
				totals[i][kind] += b.Sub(a).Minutes()
			}
		}
	}
	drops := make([]string, count)
	for i, total := range totals {
		best := 0.0
		drops[i] = "none"
		for _, kind := range []string{"task", "other", "distraction"} {
			if total[kind] > best {
				drops[i], best = kind, total[kind]
			}
		}
	}
	return drops, nil
}

func (s *Server) needEarn(writer http.ResponseWriter, request *http.Request) (store.EarnStore, bool) {
	if !s.deviceOrOwner(writer, request) {
		return nil, false
	}
	earns, ok := s.earnStore()
	if !ok {
		writeError(writer, http.StatusServiceUnavailable, "store_unavailable", "tasks are not stored here")
	}
	return earns, ok
}

func readEarnBody(writer http.ResponseWriter, request *http.Request, value any) bool {
	decoder := json.NewDecoder(http.MaxBytesReader(writer, request.Body, 1<<20))
	if err := decoder.Decode(value); err != nil && !errors.Is(err, io.EOF) {
		writeError(writer, http.StatusBadRequest, "invalid_json", err.Error())
		return false
	}
	return true
}

func (s *Server) writeEarnError(writer http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, store.ErrInvalidAgentChange):
		writeError(writer, http.StatusBadRequest, "invalid_change", err.Error())
	case errors.Is(err, store.ErrNotFound):
		writeError(writer, http.StatusNotFound, "not_found", err.Error())
	default:
		var conflict interface{ Error() string }
		if errors.As(err, &conflict) && isEarnConflict(err) {
			writeError(writer, http.StatusConflict, "not_now", err.Error())
			return
		}
		writeError(writer, http.StatusServiceUnavailable, "store_unavailable", err.Error())
	}
}

func isEarnConflict(err error) bool {
	for _, known := range []error{earn.ErrInBreak, earn.ErrRunning, earn.ErrNoTask, earn.ErrCannotOpen, earn.ErrNotFree, earn.ErrDayOver, errNotToday, errBackdate} {
		if errors.Is(err, known) {
			return true
		}
	}
	return false
}

var (
	errNotToday = errors.New("only today can be changed this way")
	errBackdate = errors.New("a session can be moved back at most an hour, never into the session before or its break")
)

// earnToday answers GET /v1/earn/today.
func (s *Server) earnTodayHandler(writer http.ResponseWriter, request *http.Request) {
	if _, ok := s.needEarn(writer, request); !ok {
		return
	}
	now := time.Now().UTC()
	_, _, state, err := s.earnToday(request.Context(), now)
	if err == nil {
		state, err = s.earnBody(request.Context(), state, now)
	}
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	writeJSON(writer, http.StatusOK, state)
}

// dayReview is a day's facts for the evening review.
type dayReview struct {
	State    earn.State           `json:"state"`
	Sessions []sessionWithInsight `json:"sessions"`
	Habits   []habitDay           `json:"habits"`
	Urgent   int                  `json:"urgent_breaks"`
	Answers  map[string]int       `json:"answers"`
	Insight  *store.Insight       `json:"insight"`
	Tomorrow earn.Plan            `json:"tomorrow"`
}

type sessionWithInsight struct {
	earn.Session
	Task     string          `json:"task,omitempty"`
	Insights json.RawMessage `json:"insights,omitempty"`
	Insight  *store.Insight  `json:"insight,omitempty"`
}

type habitDay struct {
	ID    int64  `json:"id"`
	Name  string `json:"name"`
	Done  bool   `json:"done"`
	Group string `json:"group,omitempty"`
}

func (s *Server) review(ctx context.Context, config policy.Config, version int64, day string, now time.Time) (dayReview, error) {
	earns, _ := s.earnStore()
	at := now
	if end := budget.DayEnd(config, day); end.Before(at) {
		at = end.Add(-time.Second)
	}
	state, err := s.earnState(ctx, config, version, day, at)
	if err != nil {
		return dayReview{}, err
	}
	review := dayReview{State: state, Sessions: []sessionWithInsight{}, Habits: []habitDay{}, Answers: map[string]int{}}
	inputs, err := s.earnInputs(ctx, config, version, day, now)
	if err != nil {
		return review, err
	}
	titles := map[int64]string{}
	for _, task := range inputs.Tasks {
		titles[task.ID] = task.Title
	}
	for _, session := range inputs.Sessions {
		item := sessionWithInsight{Session: session}
		if session.TaskID != nil {
			item.Task = titles[*session.TaskID]
		}
		if raw, err := earns.PomodoroInsights(ctx, session.ID); err == nil && len(raw) > 0 {
			item.Insights = raw
		}
		if item.Insight, err = earns.LatestInsight(ctx, "session", strconv.FormatInt(session.ID, 10)); err != nil {
			return review, err
		}
		if session.Kind == earn.SessionWork {
			answer := session.Answer
			if answer == "" {
				answer = "unanswered"
			}
			review.Answers[answer]++
		}
		review.Sessions = append(review.Sessions, item)
	}
	for _, event := range inputs.Events {
		if event.Kind == earn.EventUrgent {
			review.Urgent++
		}
	}
	done := map[int64]bool{}
	for _, event := range inputs.HabitEvents {
		if event.Day == day {
			done[event.HabitID] = event.Action == budget.ActionTick
		}
	}
	weekday := func() time.Weekday { d, _ := time.Parse("2006-01-02", day); return d.Weekday() }()
	for _, habit := range inputs.Habits {
		if habit.ArchivedAt != nil || !habit.Weekdays.Has(weekday) {
			continue
		}
		review.Habits = append(review.Habits, habitDay{ID: habit.ID, Name: habit.Name, Done: done[habit.ID], Group: habit.Group})
	}
	if review.Insight, err = earns.LatestInsight(ctx, "day", day); err != nil {
		return review, err
	}
	next := budget.AddDays(day, 1)
	plan, err := earns.EarnPlan(ctx, next)
	if err != nil {
		return review, err
	}
	if plan != nil {
		review.Tomorrow = *plan
	} else {
		review.Tomorrow = earn.SuggestPlan(inputs.Tasks, next, inputs.Plan, state.Settings, budget.DayEnd(config, next))
	}
	return review, nil
}

// earnDay answers GET /v1/earn/day/{day}: the day's state and review.
func (s *Server) earnDay(writer http.ResponseWriter, request *http.Request) {
	if _, ok := s.needEarn(writer, request); !ok {
		return
	}
	day := request.PathValue("day")
	if _, err := time.Parse("2006-01-02", day); err != nil {
		writeError(writer, http.StatusBadRequest, "invalid_day", "day is YYYY-MM-DD")
		return
	}
	config, version, err := store.PolicyInForce(request.Context(), s.repository)
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	review, err := s.review(request.Context(), config, version, day, time.Now().UTC())
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	writeJSON(writer, http.StatusOK, review)
}

func (s *Server) goals(writer http.ResponseWriter, request *http.Request) {
	earns, ok := s.needEarn(writer, request)
	if !ok {
		return
	}
	if request.Method == http.MethodGet {
		goals, err := earns.ListGoals(request.Context())
		if err != nil {
			s.writeEarnError(writer, err)
			return
		}
		writeJSON(writer, http.StatusOK, map[string]any{"goals": goals})
		return
	}
	var change store.GoalChange
	if !readEarnBody(writer, request, &change) {
		return
	}
	change.Action, change.ID = "add", nil
	if request.Method == http.MethodPatch {
		id, err := strconv.ParseInt(request.PathValue("id"), 10, 64)
		if err != nil {
			writeError(writer, http.StatusBadRequest, "invalid_id", "id is a number")
			return
		}
		change.Action, change.ID = "update", &id
	}
	logged, goals, err := earns.ApplyGoalChanges(request.Context(), []store.GoalChange{change}, "Changed in the app ("+requestSource(request)+")")
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	s.forgetEarn()
	writeJSON(writer, http.StatusOK, map[string]any{"goal": goals[0], "change_id": logged.ID})
}

func (s *Server) tasks(writer http.ResponseWriter, request *http.Request) {
	earns, ok := s.needEarn(writer, request)
	if !ok {
		return
	}
	if request.Method == http.MethodGet {
		tasks, err := earns.ListWorkTasks(request.Context())
		if err != nil {
			s.writeEarnError(writer, err)
			return
		}
		targets, err := earns.TaskTargets(request.Context())
		if err != nil {
			s.writeEarnError(writer, err)
			return
		}
		writeJSON(writer, http.StatusOK, map[string]any{"tasks": tasks, "targets": targets})
		return
	}
	var change store.WorkTaskChange
	if !readEarnBody(writer, request, &change) {
		return
	}
	change.Action, change.ID = "add", nil
	if request.Method == http.MethodPatch {
		id, err := strconv.ParseInt(request.PathValue("id"), 10, 64)
		if err != nil {
			writeError(writer, http.StatusBadRequest, "invalid_id", "id is a number")
			return
		}
		change.Action, change.ID = "update", &id
	}
	logged, tasks, err := earns.ApplyWorkTaskChanges(request.Context(), []store.WorkTaskChange{change}, "Changed in the app ("+requestSource(request)+")")
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	s.forgetEarn()
	writeJSON(writer, http.StatusOK, map[string]any{"task": tasks[0], "change_id": logged.ID})
}

// taskDone marks a task done (or not) for today.
func (s *Server) taskDone(done bool) http.HandlerFunc {
	return func(writer http.ResponseWriter, request *http.Request) {
		earns, ok := s.needEarn(writer, request)
		if !ok {
			return
		}
		id, err := strconv.ParseInt(request.PathValue("id"), 10, 64)
		if err != nil {
			writeError(writer, http.StatusBadRequest, "invalid_id", "id is a number")
			return
		}
		var body struct {
			Day string `json:"day"`
		}
		if !readEarnBody(writer, request, &body) {
			return
		}
		now := time.Now().UTC()
		config, version, state, err := s.earnToday(request.Context(), now)
		if err != nil {
			s.writeEarnError(writer, err)
			return
		}
		if body.Day != "" && body.Day != state.Day {
			s.writeEarnError(writer, errNotToday)
			return
		}
		kind := earn.EventTaskDone
		if !done {
			kind = earn.EventTaskUndone
		}
		if _, err := earns.RecordEarnEvent(request.Context(), earn.Event{Day: state.Day, Kind: kind, Ref: strconv.FormatInt(id, 10), At: now}, requestSource(request)); err != nil {
			s.writeEarnError(writer, err)
			return
		}
		// Done while working ends the session; its break follows.
		if done && state.Session != nil && state.Session.Phase != policy.EarnBreak && state.Session.TaskID != nil && *state.Session.TaskID == id {
			reason := "done"
			if _, err := earns.UpdatePomodoro(request.Context(), state.Session.ID, store.PomodoroUpdate{EndedAt: &now, EndReason: &reason}); err != nil {
				s.writeEarnError(writer, err)
				return
			}
		}
		// A one-off task done is finished for good.
		if done {
			if tasks, err := earns.ListWorkTasks(request.Context()); err == nil {
				for _, task := range tasks {
					if task.ID == id && task.Kind == earn.KindOneOff && task.FinishedAt == nil {
						finished := true
						_, _, _ = earns.ApplyWorkTaskChanges(request.Context(), []store.WorkTaskChange{{Action: "update", ID: &id, Finished: &finished}}, "Marked done ("+requestSource(request)+")")
					}
				}
			}
		}
		s.forgetEarn()
		s.respondEarn(writer, request, config, version, now)
	}
}

func (s *Server) respondEarn(writer http.ResponseWriter, request *http.Request, config policy.Config, version int64, now time.Time) {
	state, err := s.earnState(request.Context(), config, version, budget.DayOf(config, now), now)
	if err == nil {
		state, err = s.earnBody(request.Context(), state, now)
	}
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	writeJSON(writer, http.StatusOK, state)
}

type planBody struct {
	Dead    bool            `json:"dead"`
	Items   []earn.PlanItem `json:"items"`
	Confirm bool            `json:"confirm"`
}

func (s *Server) earnPlan(writer http.ResponseWriter, request *http.Request) {
	earns, ok := s.needEarn(writer, request)
	if !ok {
		return
	}
	day := request.PathValue("day")
	if _, err := time.Parse("2006-01-02", day); err != nil {
		writeError(writer, http.StatusBadRequest, "invalid_day", "day is YYYY-MM-DD")
		return
	}
	now := time.Now().UTC()
	config, version, err := store.PolicyInForce(request.Context(), s.repository)
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	if request.Method == http.MethodGet {
		state, err := s.earnState(request.Context(), config, version, day, now)
		if err != nil {
			s.writeEarnError(writer, err)
			return
		}
		tasks, _ := earns.ListWorkTasks(request.Context())
		writeJSON(writer, http.StatusOK, map[string]any{"plan": state.Plan, "tasks": tasks})
		return
	}
	var body planBody
	if !readEarnBody(writer, request, &body) {
		return
	}
	if day < budget.DayOf(config, now) {
		s.writeEarnError(writer, errNotToday)
		return
	}
	tasks, err := earns.ListWorkTasks(request.Context())
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	known := map[int64]earn.Task{}
	for _, task := range tasks {
		known[task.ID] = task
	}
	plan := earn.Plan{Day: day, Dead: body.Dead, Items: []earn.PlanItem{}, Source: requestSource(request)}
	seen := map[int64]bool{}
	for _, item := range body.Items {
		task, ok := known[item.TaskID]
		if !ok || seen[item.TaskID] || task.ArchivedAt != nil {
			writeError(writer, http.StatusBadRequest, "invalid_plan", "every item names a task once, and an archived task can't be planned")
			return
		}
		seen[item.TaskID] = true
		// A target below the task's minimum is only for a dead day.
		if !body.Dead && item.Minutes < task.MinMinutes {
			item.Minutes = task.MinMinutes
		}
		if task.MaxMinutes > 0 && item.Minutes > task.MaxMinutes {
			item.Minutes = task.MaxMinutes
		}
		if item.Minutes <= 0 {
			item.Minutes = earn.DefaultMinutes(task, config.EarnAt(now).Filled())
		}
		plan.Items = append(plan.Items, item)
	}
	if body.Confirm {
		plan.ConfirmedAt = &now
	} else if before, err := earns.EarnPlan(request.Context(), day); err == nil && before != nil {
		plan.ConfirmedAt = before.ConfirmedAt
	}
	logged, saved, err := earns.SaveEarnPlan(request.Context(), plan, "Planned in the app ("+requestSource(request)+")")
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	s.forgetEarn()
	writeJSON(writer, http.StatusOK, map[string]any{"plan": saved, "change_id": logged.ID})
}

type sessionBody struct {
	Kind      string     `json:"kind"`
	TaskID    *int64     `json:"task_id"`
	Done      bool       `json:"done"`
	Answer    string     `json:"answer"`
	Note      string     `json:"note"`
	StartedAt *time.Time `json:"started_at"`
}

func (s *Server) startSession(writer http.ResponseWriter, request *http.Request) {
	earns, ok := s.needEarn(writer, request)
	if !ok {
		return
	}
	var body sessionBody
	if !readEarnBody(writer, request, &body) {
		return
	}
	now := time.Now().UTC()
	config, version, state, err := s.earnToday(request.Context(), now)
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	if !state.Enabled {
		writeError(writer, http.StatusConflict, "not_now", "earning is off")
		return
	}
	session, err := earn.NewSession(state, body.Kind, body.TaskID, now)
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	session.Source = requestSource(request)
	if _, err := earns.CreatePomodoro(request.Context(), session); err != nil {
		s.writeEarnError(writer, err)
		return
	}
	s.forgetEarn()
	s.respondEarn(writer, request, config, version, now)
}

func (s *Server) sessionAction(action string) http.HandlerFunc {
	return func(writer http.ResponseWriter, request *http.Request) {
		earns, ok := s.needEarn(writer, request)
		if !ok {
			return
		}
		id, err := strconv.ParseInt(request.PathValue("id"), 10, 64)
		if err != nil {
			writeError(writer, http.StatusBadRequest, "invalid_id", "id is a number")
			return
		}
		var body sessionBody
		if !readEarnBody(writer, request, &body) {
			return
		}
		now := time.Now().UTC()
		config, version, state, err := s.earnToday(request.Context(), now)
		if err != nil {
			s.writeEarnError(writer, err)
			return
		}
		session, err := earns.Pomodoro(request.Context(), id)
		if err != nil {
			s.writeEarnError(writer, err)
			return
		}
		update := store.PomodoroUpdate{}
		switch action {
		case "stop":
			if session.EndedAt != nil || !now.Before(session.OpenEnd(state.Settings.WorkMinutes)) {
				break
			}
			reason := "stopped"
			if body.Done {
				reason = "done"
			}
			update.EndedAt, update.EndReason = &now, &reason
			if body.Done && session.TaskID != nil {
				if _, err := earns.RecordEarnEvent(request.Context(), earn.Event{Day: state.Day, Kind: earn.EventTaskDone, Ref: strconv.FormatInt(*session.TaskID, 10), At: now}, requestSource(request)); err != nil {
					s.writeEarnError(writer, err)
					return
				}
			}
		case "answer":
			switch body.Answer {
			case "yes", "partly", "no":
			default:
				writeError(writer, http.StatusBadRequest, "invalid_answer", "answer is yes, partly or no")
				return
			}
			note := strings.TrimSpace(body.Note)
			if len([]rune(note)) > 1000 {
				note = string([]rune(note)[:1000])
			}
			update.Answer, update.Note, update.AnsweredAt = &body.Answer, &note, &now
			// "Yes" teaches the task what its work looks like.
			if body.Answer == "yes" && session.TaskID != nil {
				insights, err := s.insightsFor(request.Context(), session, state.Settings.WorkMinutes, now)
				if err != nil {
					s.writeEarnError(writer, err)
					return
				}
				learned := []store.TaskTarget{}
				for _, item := range insights.Seen {
					if item.Minutes >= 2 && item.Label != "distraction" {
						sessionID := session.ID
						learned = append(learned, store.TaskTarget{TaskID: *session.TaskID, Kind: item.Kind, Value: strings.ToLower(item.Name), SessionID: &sessionID})
					}
				}
				if err := earns.LearnTaskTargets(request.Context(), learned); err != nil {
					s.writeEarnError(writer, err)
					return
				}
				if encoded, err := json.Marshal(insights); err == nil {
					update.Insights = encoded
				}
			}
		case "backdate":
			if body.StartedAt == nil {
				writeError(writer, http.StatusBadRequest, "invalid_start", "started_at is required")
				return
			}
			sessions, err := earns.Pomodoros(request.Context(), state.Day, state.Day)
			if err != nil {
				s.writeEarnError(writer, err)
				return
			}
			start := body.StartedAt.UTC()
			if session.Kind != earn.SessionWork || !start.Before(session.StartedAt) || start.Before(earn.BackdateLimit(state, sessions, session)) {
				s.writeEarnError(writer, errBackdate)
				return
			}
			from := session.StartedAt
			update.StartedAt, update.BackdatedFrom = &start, &from
		}
		if _, err := earns.UpdatePomodoro(request.Context(), id, update); err != nil {
			s.writeEarnError(writer, err)
			return
		}
		s.forgetEarn()
		s.respondEarn(writer, request, config, version, now)
	}
}

// urgentBreak ends the running break for something urgent. Distractions
// stay closed; it is logged.
func (s *Server) urgentBreak(writer http.ResponseWriter, request *http.Request) {
	earns, ok := s.needEarn(writer, request)
	if !ok {
		return
	}
	now := time.Now().UTC()
	config, version, state, err := s.earnToday(request.Context(), now)
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	if state.Session == nil || state.Session.Phase != policy.EarnBreak {
		writeError(writer, http.StatusConflict, "not_now", "no break is running")
		return
	}
	if _, err := earns.UpdatePomodoro(request.Context(), state.Session.ID, store.PomodoroUpdate{UrgentAt: &now}); err != nil {
		s.writeEarnError(writer, err)
		return
	}
	if _, err := earns.RecordEarnEvent(request.Context(), earn.Event{Day: state.Day, Kind: earn.EventUrgent, Ref: strconv.FormatInt(state.Session.ID, 10), At: now}, requestSource(request)); err != nil {
		s.writeEarnError(writer, err)
		return
	}
	s.forgetEarn()
	s.respondEarn(writer, request, config, version, now)
}

// recovery records a calm thing done on a dead day.
func (s *Server) recovery(writer http.ResponseWriter, request *http.Request) {
	earns, ok := s.needEarn(writer, request)
	if !ok {
		return
	}
	var body struct {
		Item string `json:"item"`
	}
	if !readEarnBody(writer, request, &body) {
		return
	}
	now := time.Now().UTC()
	config, version, state, err := s.earnToday(request.Context(), now)
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	found := false
	for _, calm := range state.Recovery {
		if strings.EqualFold(calm.Item, strings.TrimSpace(body.Item)) {
			found, body.Item = true, calm.Item
		}
	}
	if !found {
		writeError(writer, http.StatusBadRequest, "invalid_item", "not one of the calm things")
		return
	}
	if _, err := earns.RecordEarnEvent(request.Context(), earn.Event{Day: state.Day, Kind: earn.EventRecovery, Ref: body.Item, At: now}, requestSource(request)); err != nil {
		s.writeEarnError(writer, err)
		return
	}
	s.forgetEarn()
	s.respondEarn(writer, request, config, version, now)
}

// listSessions answers GET /v1/earn/sessions?from=&to= (days).
func (s *Server) listSessions(writer http.ResponseWriter, request *http.Request) {
	earns, ok := s.needEarn(writer, request)
	if !ok {
		return
	}
	config, _, err := store.PolicyInForce(request.Context(), s.repository)
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	today := budget.DayOf(config, time.Now())
	from, to := request.URL.Query().Get("from"), request.URL.Query().Get("to")
	if to == "" {
		to = today
	}
	if from == "" {
		from = budget.AddDays(to, -6)
	}
	sessions, err := earns.Pomodoros(request.Context(), from, to)
	if err != nil {
		s.writeEarnError(writer, err)
		return
	}
	writeJSON(writer, http.StatusOK, map[string]any{"sessions": sessions})
}

// AdvanceEarn is the server's minute job: a half session the owner keeps
// working in becomes a full one just before its half ends; free time with
// distraction use starts a free session; the wind-down's insights are kept
// with the session.
func (s *Server) AdvanceEarn(ctx context.Context, now time.Time) error {
	earns, ok := s.earnStore()
	if !ok {
		return nil
	}
	config, version, state, err := s.earnToday(ctx, now)
	if err != nil || !state.Enabled {
		return err
	}
	changed := false
	work := state.Settings.WorkMinutes
	if session := state.Session; session != nil && session.Kind == earn.SessionWork {
		openEnd := session.OpenEnd(work)
		if session.Half && session.ExtendedAt == nil && session.EndedAt == nil && !now.Before(openEnd.Add(-90*time.Second)) && now.Before(openEnd) {
			active, err := s.activeOnWork(ctx, now.Add(-3*time.Minute), now)
			if err != nil {
				return err
			}
			if active {
				if _, err := earns.UpdatePomodoro(ctx, session.ID, store.PomodoroUpdate{ExtendedAt: &now}); err != nil {
					return err
				}
				changed = true
			}
		}
		// Keep the insights once the open part is over.
		if !now.Before(openEnd) && now.Before(openEnd.Add(2*time.Minute)) {
			if insights, err := s.insightsFor(ctx, session.Session, work, now); err == nil {
				if encoded, err := json.Marshal(insights); err == nil {
					_, _ = earns.UpdatePomodoro(ctx, session.ID, store.PomodoroUpdate{Insights: encoded})
				}
			}
		}
	}
	if state.Free && state.Session == nil {
		used, err := s.distractionUsed(ctx, config, now.Add(-2*time.Minute), now)
		if err != nil {
			return err
		}
		if used {
			if session, err := earn.NewSession(state, earn.SessionFree, nil, now); err == nil {
				session.Source = "server"
				if _, err := earns.CreatePomodoro(ctx, session); err != nil {
					return err
				}
				changed = true
			}
		}
	}
	if changed {
		s.forgetEarn()
		if s.config.Changes != nil {
			s.config.Changes.Changed()
		}
	}
	_ = version
	return nil
}

// activeOnWork reports whether the owner used something that is not a
// distraction in [from, to) on any device.
func (s *Server) activeOnWork(ctx context.Context, from, to time.Time) (bool, error) {
	records, _, err := s.repository.ActivityRecords(ctx, from.Add(-30*time.Minute), to)
	if err != nil {
		return false, err
	}
	labels, err := s.repository.ListActivityLabels(ctx)
	if err != nil {
		return false, err
	}
	summary := store.LabelsForSummary(labels)
	for _, segment := range activity.Build(records, from, to).Segments {
		if segment.End.After(from) && activity.LabelFor(summary, segment) != "distraction" && segment.End.Sub(segment.Start) >= 20*time.Second {
			return true, nil
		}
	}
	return false, nil
}

// distractionUsed reports whether a distraction was in front in [from, to).
func (s *Server) distractionUsed(ctx context.Context, config policy.Config, from, to time.Time) (bool, error) {
	records, _, err := s.repository.ActivityRecords(ctx, from.Add(-30*time.Minute), to)
	if err != nil {
		return false, err
	}
	labels, err := s.repository.ListActivityLabels(ctx)
	if err != nil {
		return false, err
	}
	summary := store.LabelsForSummary(labels)
	for _, segment := range activity.Build(records, from, to).Segments {
		if segment.End.After(from) && activity.LabelFor(summary, segment) == "distraction" {
			return true, nil
		}
	}
	return false, nil
}

// reviewPrompt asks the assistant for the insight the owner reads in the
// evening review.
func reviewPrompt(scope, key string, facts any) string {
	encoded, _ := json.Marshal(facts)
	return strings.Join([]string{
		"You review a person's " + scope + " (" + key + ") for them. They have AuDHD: starting work is the hard part, and once started they keep going.",
		"Their system: tasks serve their goals, work runs in pomodoros with breaks that are real rest, and distractions are earned by work and habits.",
		"Below are the facts the system recorded. Missing data is not inactivity.",
		"Write 3 to 6 short plain sentences they read tonight: what they actually did and did not do against the plan, what helped them start or keep going,",
		"what pulled them away (rabbit holes, unanswered questions, breaks ended as urgent), and one concrete suggestion for tomorrow's plan.",
		"Never scold, shame or praise loudly; never call a run broken; no greetings, no lists, no emoji. Answer with the text only.",
		"",
		"Facts: " + string(encoded),
	}, "\n")
}

// compactReview is a day's review with only what the assistant needs.
func compactReview(review dayReview) map[string]any {
	tasks := []any{}
	for _, task := range review.State.Tasks {
		tasks = append(tasks, map[string]any{"task": task.Title, "goal": task.Goal, "target_minutes": task.Target, "worked_minutes": task.Worked,
			"level": task.Level, "done": task.Done, "marked_done": task.Marked})
	}
	sessions := []any{}
	for _, session := range review.Sessions {
		item := map[string]any{"kind": session.Kind, "task": session.Task, "start": session.StartedAt.Format(time.RFC3339), "minutes": session.Minutes,
			"answer": session.Answer, "note": session.Note, "end_reason": session.EndReason, "urgent_break": session.UrgentAt != nil}
		if len(session.Insights) > 0 {
			item["seen"] = json.RawMessage(session.Insights)
		}
		sessions = append(sessions, item)
	}
	return map[string]any{"day": review.State.Day, "dead_day": review.State.Dead, "plan_confirmed": review.State.Confirmed, "tasks": tasks,
		"all_done": review.State.Free, "habits": review.Habits, "sessions": sessions, "answers": review.Answers, "urgent_breaks": review.Urgent,
		"earned_minutes": review.State.Bank.Earned, "spent_minutes": review.State.Bank.Spent}
}

// WriteReviews has the assistant write the day's insight an hour before
// bedtime (or before the day ends), the week's on Sunday and the month's on
// its last day, once each. compose takes the prompt and returns the text.
func (s *Server) WriteReviews(ctx context.Context, compose func(context.Context, string) (string, error), now time.Time) error {
	earns, ok := s.earnStore()
	if !ok {
		return nil
	}
	config, version, err := store.PolicyInForce(ctx, s.repository)
	if err != nil || !config.EarnAt(now).Enabled {
		return err
	}
	day := budget.DayOf(config, now)
	due := budget.DayEnd(config, day).Add(-time.Hour)
	if bedtime, ok := budget.BedtimeStart(config, day); ok {
		due = bedtime.Add(-time.Hour)
	}
	if now.Before(due) {
		return nil
	}
	write := func(scope, key string, facts any) error {
		existing, err := earns.LatestInsight(ctx, scope, key)
		if err != nil || existing != nil {
			return err
		}
		text, err := compose(ctx, reviewPrompt(scope, key, facts))
		if err != nil {
			return err
		}
		text = strings.TrimSpace(text)
		if text == "" {
			return nil
		}
		if runes := []rune(text); len(runes) > 8000 {
			text = string(runes[:8000])
		}
		_, err = earns.SaveInsight(ctx, store.Insight{Scope: scope, Key: key, Text: text, Author: "assistant:auto"})
		return err
	}
	review, err := s.review(ctx, config, version, day, now)
	if err != nil {
		return err
	}
	if err := write("day", day, compactReview(review)); err != nil {
		return err
	}
	date, _ := time.Parse("2006-01-02", day)
	days := func(first string, count int) ([]any, error) {
		list := []any{}
		for i := 0; i < count; i++ {
			d := budget.AddDays(first, i)
			r, err := s.review(ctx, config, version, d, now)
			if err != nil {
				return nil, err
			}
			list = append(list, compactReview(r))
		}
		return list, nil
	}
	if date.Weekday() == time.Sunday {
		monday := budget.AddDays(day, -6)
		facts, err := days(monday, 7)
		if err != nil {
			return err
		}
		if err := write("week", monday, facts); err != nil {
			return err
		}
	}
	if date.AddDate(0, 0, 1).Month() != date.Month() {
		first := date.Format("2006-01") + "-01"
		facts, err := days(first, date.Day())
		if err != nil {
			return err
		}
		if err := write("month", date.Format("2006-01"), facts); err != nil {
			return err
		}
	}
	return nil
}
