package store

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/rimexe0/telemetry/internal/budget"
	"github.com/rimexe0/telemetry/internal/earn"
	"github.com/rimexe0/telemetry/internal/policy"
)

// Change kinds for goals, tasks and plans (2026-11-29). Each change is
// logged with what it replaced and can be reverted.
const (
	AgentChangeGoals     = "goals"
	AgentChangeWorkTasks = "work_tasks"
	AgentChangeEarnPlan  = "earn_plan"
)

// GoalChange adds or changes a goal. Fields left out stay as they are.
type GoalChange struct {
	Action   string   `json:"action"`
	ID       *int64   `json:"id,omitempty"`
	Title    *string  `json:"title,omitempty"`
	Serves   *[]int64 `json:"serves,omitempty"`
	Position *int     `json:"position,omitempty"`
	Archived *bool    `json:"archived,omitempty"`
}

// WorkTaskChange adds or changes a task. Fields left out stay as they are; a
// level of 0 clears it, a goal of 0 clears it.
type WorkTaskChange struct {
	Action         string           `json:"action"`
	ID             *int64           `json:"id,omitempty"`
	Title          *string          `json:"title,omitempty"`
	GoalID         *int64           `json:"goal_id,omitempty"`
	Kind           *string          `json:"kind,omitempty"`
	Weekdays       *budget.Weekdays `json:"weekdays,omitempty"`
	MinMinutes     *int             `json:"min_minutes,omitempty"`
	MaxMinutes     *int             `json:"max_minutes,omitempty"`
	DefaultMinutes *int             `json:"default_minutes,omitempty"`
	Level2Minutes  *int             `json:"level2_minutes,omitempty"`
	Level3Minutes  *int             `json:"level3_minutes,omitempty"`
	Notes          *string          `json:"notes,omitempty"`
	Position       *int             `json:"position,omitempty"`
	Archived       *bool            `json:"archived,omitempty"`
	Finished       *bool            `json:"finished,omitempty"`
}

func cleanTitle(title string) (string, error) {
	title = strings.TrimSpace(title)
	if title == "" || len([]rune(title)) > 200 {
		return "", errors.New("a title is 1 to 200 characters")
	}
	return title, nil
}

const goalColumns = `id, title, serves, position, created_at, archived_at`

func scanGoal(row pgx.Row) (earn.Goal, error) {
	var goal earn.Goal
	err := row.Scan(&goal.ID, &goal.Title, &goal.Serves, &goal.Position, &goal.CreatedAt, &goal.ArchivedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return goal, ErrNotFound
	}
	if goal.Serves == nil {
		goal.Serves = []int64{}
	}
	return goal, err
}

func (p *Postgres) ListGoals(ctx context.Context) ([]earn.Goal, error) {
	rows, err := p.pool.Query(ctx, `SELECT `+goalColumns+` FROM goals ORDER BY position, id LIMIT 500`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	goals := []earn.Goal{}
	for rows.Next() {
		goal, err := scanGoal(rows)
		if err != nil {
			return nil, err
		}
		goals = append(goals, goal)
	}
	return goals, rows.Err()
}

func applyGoalsTx(ctx context.Context, tx pgx.Tx, changes []GoalChange) ([]earn.Goal, []GoalChange, error) {
	if len(changes) == 0 || len(changes) > 50 {
		return nil, nil, fmt.Errorf("%w: give 1 to 50 changes", ErrInvalidAgentChange)
	}
	written, inverse := []earn.Goal{}, []GoalChange{}
	for i, change := range changes {
		bad := func(format string, args ...any) error {
			return fmt.Errorf("%w: change %d: %s", ErrInvalidAgentChange, i+1, fmt.Sprintf(format, args...))
		}
		var goal earn.Goal
		switch change.Action {
		case "add":
			if change.Title == nil {
				return nil, nil, bad("a new goal needs a title")
			}
			goal = earn.Goal{Serves: []int64{}}
		case "update":
			if change.ID == nil {
				return nil, nil, bad("name the goal by id")
			}
			before, err := scanGoal(tx.QueryRow(ctx, `SELECT `+goalColumns+` FROM goals WHERE id = $1 FOR UPDATE`, *change.ID))
			if errors.Is(err, ErrNotFound) {
				return nil, nil, bad("goal %d does not exist", *change.ID)
			}
			if err != nil {
				return nil, nil, err
			}
			goal = before
			title, position, serves, archived := before.Title, before.Position, append([]int64{}, before.Serves...), before.ArchivedAt != nil
			inverse = append(inverse, GoalChange{Action: "update", ID: &before.ID, Title: &title, Position: &position, Serves: &serves, Archived: &archived})
		default:
			return nil, nil, bad("action must be add or update")
		}
		if change.Title != nil {
			title, err := cleanTitle(*change.Title)
			if err != nil {
				return nil, nil, bad("%v", err)
			}
			goal.Title = title
		}
		if change.Serves != nil {
			goal.Serves = []int64{}
			for _, id := range *change.Serves {
				if id > 0 && id != goal.ID {
					goal.Serves = append(goal.Serves, id)
				}
			}
		}
		if change.Position != nil {
			goal.Position = *change.Position
		}
		if change.Archived != nil {
			if *change.Archived && goal.ArchivedAt == nil {
				now := time.Now().UTC()
				goal.ArchivedAt = &now
			} else if !*change.Archived {
				goal.ArchivedAt = nil
			}
		}
		var err error
		if change.Action == "add" {
			if change.Position == nil {
				if err := tx.QueryRow(ctx, `SELECT COALESCE(MAX(position) + 1, 0) FROM goals WHERE archived_at IS NULL`).Scan(&goal.Position); err != nil {
					return nil, nil, err
				}
			}
			goal, err = scanGoal(tx.QueryRow(ctx, `INSERT INTO goals (title, serves, position) VALUES ($1, $2, $3) RETURNING `+goalColumns, goal.Title, goal.Serves, goal.Position))
			if err == nil {
				archived := true
				inverse = append(inverse, GoalChange{Action: "update", ID: &goal.ID, Archived: &archived})
			}
		} else {
			goal, err = scanGoal(tx.QueryRow(ctx, `UPDATE goals SET title = $2, serves = $3, position = $4, archived_at = $5, updated_at = now() WHERE id = $1 RETURNING `+goalColumns,
				goal.ID, goal.Title, goal.Serves, goal.Position, goal.ArchivedAt))
		}
		if err != nil {
			return nil, nil, err
		}
		written = append(written, goal)
	}
	return written, inverse, nil
}

// ApplyGoalChanges applies goal changes and logs them with what they
// replaced.
func (p *Postgres) ApplyGoalChanges(ctx context.Context, changes []GoalChange, reason string) (AgentChange, []earn.Goal, error) {
	reason, err := validReason(reason)
	if err != nil {
		return AgentChange{}, nil, err
	}
	tx, err := p.pool.Begin(ctx)
	if err != nil {
		return AgentChange{}, nil, err
	}
	defer tx.Rollback(ctx)
	written, inverse, err := applyGoalsTx(ctx, tx, changes)
	if err != nil {
		return AgentChange{}, nil, err
	}
	logged, err := insertAgentChange(ctx, tx, AgentChangeGoals, changes, inverse, reason, nil, nil)
	if err != nil {
		return AgentChange{}, nil, err
	}
	return logged, written, tx.Commit(ctx)
}

const workTaskColumns = `id, title, goal_id, kind, weekdays, min_minutes, max_minutes, default_minutes, level2_minutes, level3_minutes,
	notes, position, created_at, archived_at, finished_at`

func scanWorkTask(row pgx.Row) (earn.Task, error) {
	var task earn.Task
	var weekdays []int16
	err := row.Scan(&task.ID, &task.Title, &task.GoalID, &task.Kind, &weekdays, &task.MinMinutes, &task.MaxMinutes, &task.DefaultMinutes,
		&task.Level2Minutes, &task.Level3Minutes, &task.Notes, &task.Position, &task.CreatedAt, &task.ArchivedAt, &task.FinishedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return task, ErrNotFound
	}
	task.Weekdays = budget.Weekdays{}
	for _, day := range weekdays {
		task.Weekdays = append(task.Weekdays, int(day))
	}
	return task, err
}

func (p *Postgres) ListWorkTasks(ctx context.Context) ([]earn.Task, error) {
	rows, err := p.pool.Query(ctx, `SELECT `+workTaskColumns+` FROM work_tasks ORDER BY position, id LIMIT 1000`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	tasks := []earn.Task{}
	for rows.Next() {
		task, err := scanWorkTask(rows)
		if err != nil {
			return nil, err
		}
		tasks = append(tasks, task)
	}
	return tasks, rows.Err()
}

func intUndo(value *int) *int {
	zero := 0
	if value == nil {
		return &zero
	}
	v := *value
	return &v
}

func applyWorkTasksTx(ctx context.Context, tx pgx.Tx, changes []WorkTaskChange) ([]earn.Task, []WorkTaskChange, error) {
	if len(changes) == 0 || len(changes) > 50 {
		return nil, nil, fmt.Errorf("%w: give 1 to 50 changes", ErrInvalidAgentChange)
	}
	written, inverse := []earn.Task{}, []WorkTaskChange{}
	for i, change := range changes {
		bad := func(format string, args ...any) error {
			return fmt.Errorf("%w: change %d: %s", ErrInvalidAgentChange, i+1, fmt.Sprintf(format, args...))
		}
		var task earn.Task
		switch change.Action {
		case "add":
			if change.Title == nil {
				return nil, nil, bad("a new task needs a title")
			}
			task = earn.Task{Kind: earn.KindRepeating, Weekdays: budget.Weekdays{}}
		case "update":
			if change.ID == nil {
				return nil, nil, bad("name the task by id")
			}
			before, err := scanWorkTask(tx.QueryRow(ctx, `SELECT `+workTaskColumns+` FROM work_tasks WHERE id = $1 FOR UPDATE`, *change.ID))
			if errors.Is(err, ErrNotFound) {
				return nil, nil, bad("task %d does not exist", *change.ID)
			}
			if err != nil {
				return nil, nil, err
			}
			task = before
			b := before
			title, kind, weekdays, notes := b.Title, b.Kind, append(budget.Weekdays{}, b.Weekdays...), b.Notes
			low, high, def, position := b.MinMinutes, b.MaxMinutes, b.DefaultMinutes, b.Position
			archived, finished := b.ArchivedAt != nil, b.FinishedAt != nil
			inverse = append(inverse, WorkTaskChange{Action: "update", ID: &b.ID, Title: &title, GoalID: linkUndo(b.GoalID), Kind: &kind,
				Weekdays: &weekdays, MinMinutes: &low, MaxMinutes: &high, DefaultMinutes: &def,
				Level2Minutes: intUndo(b.Level2Minutes), Level3Minutes: intUndo(b.Level3Minutes), Notes: &notes, Position: &position,
				Archived: &archived, Finished: &finished})
		default:
			return nil, nil, bad("action must be add or update")
		}
		if change.Title != nil {
			title, err := cleanTitle(*change.Title)
			if err != nil {
				return nil, nil, bad("%v", err)
			}
			task.Title = title
		}
		if change.GoalID != nil {
			if *change.GoalID <= 0 {
				task.GoalID = nil
			} else {
				id := *change.GoalID
				task.GoalID = &id
			}
		}
		if change.Kind != nil {
			switch *change.Kind {
			case earn.KindOneOff, earn.KindRepeating, earn.KindProgressing:
				task.Kind = *change.Kind
			default:
				return nil, nil, bad("kind is one_off, repeating or progressing")
			}
		}
		if change.Weekdays != nil {
			task.Weekdays = *change.Weekdays
		}
		minutes := func(value *int, target *int) error {
			if value == nil {
				return nil
			}
			if *value < 0 || *value > 1440 {
				return bad("minutes are 0 to 1440")
			}
			*target = *value
			return nil
		}
		for _, pair := range []struct {
			value  *int
			target *int
		}{{change.MinMinutes, &task.MinMinutes}, {change.MaxMinutes, &task.MaxMinutes}, {change.DefaultMinutes, &task.DefaultMinutes}} {
			if err := minutes(pair.value, pair.target); err != nil {
				return nil, nil, err
			}
		}
		level := func(value *int, target **int) {
			if value == nil {
				return
			}
			if *value <= 0 {
				*target = nil
				return
			}
			v := min(*value, 1440)
			*target = &v
		}
		level(change.Level2Minutes, &task.Level2Minutes)
		level(change.Level3Minutes, &task.Level3Minutes)
		if task.MaxMinutes > 0 && task.MinMinutes > task.MaxMinutes {
			return nil, nil, bad("min_minutes is more than max_minutes")
		}
		if change.Notes != nil {
			task.Notes = strings.TrimSpace(*change.Notes)
			if len([]rune(task.Notes)) > 2000 {
				return nil, nil, bad("notes are at most 2000 characters")
			}
		}
		if change.Position != nil {
			task.Position = *change.Position
		}
		now := time.Now().UTC()
		if change.Archived != nil {
			if *change.Archived && task.ArchivedAt == nil {
				task.ArchivedAt = &now
			} else if !*change.Archived {
				task.ArchivedAt = nil
			}
		}
		if change.Finished != nil {
			if *change.Finished && task.FinishedAt == nil {
				task.FinishedAt = &now
			} else if !*change.Finished {
				task.FinishedAt = nil
			}
		}
		var err error
		if change.Action == "add" {
			if change.Position == nil {
				if err := tx.QueryRow(ctx, `SELECT COALESCE(MAX(position) + 1, 0) FROM work_tasks WHERE archived_at IS NULL`).Scan(&task.Position); err != nil {
					return nil, nil, err
				}
			}
			task, err = scanWorkTask(tx.QueryRow(ctx, `INSERT INTO work_tasks (title, goal_id, kind, weekdays, min_minutes, max_minutes, default_minutes,
				level2_minutes, level3_minutes, notes, position, archived_at, finished_at) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13)
				RETURNING `+workTaskColumns, task.Title, task.GoalID, task.Kind, weekdaysColumn(task.Weekdays), task.MinMinutes, task.MaxMinutes,
				task.DefaultMinutes, task.Level2Minutes, task.Level3Minutes, task.Notes, task.Position, task.ArchivedAt, task.FinishedAt))
			if err == nil {
				archived := true
				inverse = append(inverse, WorkTaskChange{Action: "update", ID: &task.ID, Archived: &archived})
			}
		} else {
			task, err = scanWorkTask(tx.QueryRow(ctx, `UPDATE work_tasks SET title = $2, goal_id = $3, kind = $4, weekdays = $5, min_minutes = $6,
				max_minutes = $7, default_minutes = $8, level2_minutes = $9, level3_minutes = $10, notes = $11, position = $12, archived_at = $13,
				finished_at = $14, updated_at = now() WHERE id = $1 RETURNING `+workTaskColumns, task.ID, task.Title, task.GoalID, task.Kind,
				weekdaysColumn(task.Weekdays), task.MinMinutes, task.MaxMinutes, task.DefaultMinutes, task.Level2Minutes, task.Level3Minutes,
				task.Notes, task.Position, task.ArchivedAt, task.FinishedAt))
		}
		if err != nil {
			return nil, nil, err
		}
		written = append(written, task)
	}
	return written, inverse, nil
}

// ApplyWorkTaskChanges applies task changes and logs them with what they
// replaced.
func (p *Postgres) ApplyWorkTaskChanges(ctx context.Context, changes []WorkTaskChange, reason string) (AgentChange, []earn.Task, error) {
	reason, err := validReason(reason)
	if err != nil {
		return AgentChange{}, nil, err
	}
	tx, err := p.pool.Begin(ctx)
	if err != nil {
		return AgentChange{}, nil, err
	}
	defer tx.Rollback(ctx)
	written, inverse, err := applyWorkTasksTx(ctx, tx, changes)
	if err != nil {
		return AgentChange{}, nil, err
	}
	logged, err := insertAgentChange(ctx, tx, AgentChangeWorkTasks, changes, inverse, reason, nil, nil)
	if err != nil {
		return AgentChange{}, nil, err
	}
	return logged, written, tx.Commit(ctx)
}

const earnPlanColumns = `id, to_char(day, 'YYYY-MM-DD'), dead, items, confirmed_at, source, created_at`

func scanEarnPlan(row pgx.Row) (earn.Plan, error) {
	var plan earn.Plan
	var items []byte
	err := row.Scan(&plan.ID, &plan.Day, &plan.Dead, &items, &plan.ConfirmedAt, &plan.Source, &plan.CreatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return plan, ErrNotFound
	}
	plan.Items = []earn.PlanItem{}
	if err == nil && len(items) > 0 {
		err = json.Unmarshal(items, &plan.Items)
	}
	return plan, err
}

// EarnPlan is the latest saved plan for a day, or nil.
func (p *Postgres) EarnPlan(ctx context.Context, day string) (*earn.Plan, error) {
	plan, err := scanEarnPlan(p.pool.QueryRow(ctx, `SELECT `+earnPlanColumns+` FROM earn_plans WHERE day = $1 ORDER BY id DESC LIMIT 1`, day))
	if errors.Is(err, ErrNotFound) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	return &plan, nil
}

// planUndo is what restores a day's plan: the plan before, or none.
type planUndo struct {
	Day    string     `json:"day"`
	Before *earn.Plan `json:"before"`
}

func saveEarnPlanTx(ctx context.Context, tx pgx.Tx, plan earn.Plan) (earn.Plan, planUndo, error) {
	before, err := scanEarnPlan(tx.QueryRow(ctx, `SELECT `+earnPlanColumns+` FROM earn_plans WHERE day = $1 ORDER BY id DESC LIMIT 1`, plan.Day))
	undo := planUndo{Day: plan.Day}
	if err == nil {
		undo.Before = &before
	} else if !errors.Is(err, ErrNotFound) {
		return earn.Plan{}, undo, err
	}
	if plan.Items == nil {
		plan.Items = []earn.PlanItem{}
	}
	items, err := json.Marshal(plan.Items)
	if err != nil {
		return earn.Plan{}, undo, err
	}
	saved, err := scanEarnPlan(tx.QueryRow(ctx, `INSERT INTO earn_plans (day, dead, items, confirmed_at, source) VALUES ($1, $2, $3, $4, $5) RETURNING `+earnPlanColumns,
		plan.Day, plan.Dead, items, plan.ConfirmedAt, plan.Source))
	return saved, undo, err
}

// SaveEarnPlan stores a day's plan as the latest and logs it with the plan
// it replaced.
func (p *Postgres) SaveEarnPlan(ctx context.Context, plan earn.Plan, reason string) (AgentChange, earn.Plan, error) {
	reason, err := validReason(reason)
	if err != nil {
		return AgentChange{}, earn.Plan{}, err
	}
	tx, err := p.pool.Begin(ctx)
	if err != nil {
		return AgentChange{}, earn.Plan{}, err
	}
	defer tx.Rollback(ctx)
	saved, undo, err := saveEarnPlanTx(ctx, tx, plan)
	if err != nil {
		return AgentChange{}, earn.Plan{}, err
	}
	logged, err := insertAgentChange(ctx, tx, AgentChangeEarnPlan, saved, undo, reason, nil, nil)
	if err != nil {
		return AgentChange{}, earn.Plan{}, err
	}
	return logged, saved, tx.Commit(ctx)
}

func revertEarnPlan(ctx context.Context, tx pgx.Tx, raw json.RawMessage) (any, any, error) {
	var undo planUndo
	if err := json.Unmarshal(raw, &undo); err != nil {
		return nil, nil, err
	}
	restore := earn.Plan{Day: undo.Day, Items: []earn.PlanItem{}, Source: "revert"}
	if undo.Before != nil {
		restore = *undo.Before
		restore.Source = "revert"
	}
	saved, previous, err := saveEarnPlanTx(ctx, tx, restore)
	return saved, previous, err
}

func revertGoals(ctx context.Context, tx pgx.Tx, raw json.RawMessage) (any, any, error) {
	var restore []GoalChange
	if err := json.Unmarshal(raw, &restore); err != nil {
		return nil, nil, err
	}
	_, inverse, err := applyGoalsTx(ctx, tx, restore)
	return restore, inverse, err
}

func revertWorkTasks(ctx context.Context, tx pgx.Tx, raw json.RawMessage) (any, any, error) {
	var restore []WorkTaskChange
	if err := json.Unmarshal(raw, &restore); err != nil {
		return nil, nil, err
	}
	_, inverse, err := applyWorkTasksTx(ctx, tx, restore)
	return restore, inverse, err
}

const pomodoroColumns = `id, kind, task_id, to_char(day, 'YYYY-MM-DD'), started_at, minutes, half, extended_at, break_minutes, long_break,
	ended_at, end_reason, urgent_at, color_minutes, gray_minutes, grayscale, answer, note, answered_at, backdated_from, source, created_at`

func scanPomodoro(row pgx.Row) (earn.Session, error) {
	var s earn.Session
	err := row.Scan(&s.ID, &s.Kind, &s.TaskID, &s.Day, &s.StartedAt, &s.Minutes, &s.Half, &s.ExtendedAt, &s.BreakMinutes, &s.LongBreak,
		&s.EndedAt, &s.EndReason, &s.UrgentAt, &s.ColorMinutes, &s.GrayMinutes, &s.Grayscale, &s.Answer, &s.Note, &s.AnsweredAt,
		&s.BackdatedFrom, &s.Source, &s.CreatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return s, ErrNotFound
	}
	return s, err
}

// Pomodoros lists the sessions of the days from first to last, included.
func (p *Postgres) Pomodoros(ctx context.Context, first, last string) ([]earn.Session, error) {
	rows, err := p.pool.Query(ctx, `SELECT `+pomodoroColumns+` FROM pomodoros WHERE day BETWEEN $1 AND $2 ORDER BY started_at, id LIMIT 5000`, first, last)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	sessions := []earn.Session{}
	for rows.Next() {
		session, err := scanPomodoro(rows)
		if err != nil {
			return nil, err
		}
		sessions = append(sessions, session)
	}
	return sessions, rows.Err()
}

// Pomodoro reads one session.
func (p *Postgres) Pomodoro(ctx context.Context, id int64) (earn.Session, error) {
	return scanPomodoro(p.pool.QueryRow(ctx, `SELECT `+pomodoroColumns+` FROM pomodoros WHERE id = $1`, id))
}

// PomodoroInsights reads the insights stored for a session, if any.
func (p *Postgres) PomodoroInsights(ctx context.Context, id int64) (json.RawMessage, error) {
	var raw []byte
	err := p.pool.QueryRow(ctx, `SELECT insights FROM pomodoros WHERE id = $1`, id).Scan(&raw)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, ErrNotFound
	}
	return raw, err
}

// CreatePomodoro stores a new session.
func (p *Postgres) CreatePomodoro(ctx context.Context, s earn.Session) (earn.Session, error) {
	return scanPomodoro(p.pool.QueryRow(ctx, `INSERT INTO pomodoros (kind, task_id, day, started_at, minutes, half, break_minutes, long_break,
		color_minutes, gray_minutes, grayscale, source) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12) RETURNING `+pomodoroColumns,
		s.Kind, s.TaskID, s.Day, s.StartedAt, s.Minutes, s.Half, s.BreakMinutes, s.LongBreak, s.ColorMinutes, s.GrayMinutes, s.Grayscale, s.Source))
}

// PomodoroUpdate changes what may change on a session. Nil fields stay.
type PomodoroUpdate struct {
	ExtendedAt    *time.Time
	EndedAt       *time.Time
	EndReason     *string
	UrgentAt      *time.Time
	Answer        *string
	Note          *string
	AnsweredAt    *time.Time
	StartedAt     *time.Time
	BackdatedFrom *time.Time
	Insights      json.RawMessage
}

// UpdatePomodoro applies an update; times already set are not moved, except
// the start when backdating.
func (p *Postgres) UpdatePomodoro(ctx context.Context, id int64, u PomodoroUpdate) (earn.Session, error) {
	var insights any
	if u.Insights != nil {
		insights = string(u.Insights)
	}
	return scanPomodoro(p.pool.QueryRow(ctx, `UPDATE pomodoros SET
		extended_at = COALESCE(extended_at, $2),
		ended_at = COALESCE(ended_at, $3),
		end_reason = CASE WHEN ended_at IS NULL AND $3::timestamptz IS NOT NULL THEN COALESCE($4, end_reason) ELSE end_reason END,
		urgent_at = COALESCE(urgent_at, $5),
		answer = COALESCE($6, answer),
		note = COALESCE($7, note),
		answered_at = COALESCE($8, answered_at),
		started_at = COALESCE($9, started_at),
		backdated_from = COALESCE(backdated_from, $10),
		insights = COALESCE($11::jsonb, insights)
		WHERE id = $1 RETURNING `+pomodoroColumns, id, u.ExtendedAt, u.EndedAt, u.EndReason, u.UrgentAt, u.Answer, u.Note, u.AnsweredAt,
		u.StartedAt, u.BackdatedFrom, insights))
}

// EarnEvents lists the events of the days from first to last.
func (p *Postgres) EarnEvents(ctx context.Context, first, last string) ([]earn.Event, error) {
	rows, err := p.pool.Query(ctx, `SELECT id, to_char(day, 'YYYY-MM-DD'), kind, ref, at, note FROM earn_events WHERE day BETWEEN $1 AND $2 ORDER BY at, id LIMIT 5000`, first, last)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	events := []earn.Event{}
	for rows.Next() {
		var event earn.Event
		if err := rows.Scan(&event.ID, &event.Day, &event.Kind, &event.Ref, &event.At, &event.Note); err != nil {
			return nil, err
		}
		events = append(events, event)
	}
	return events, rows.Err()
}

// RecordEarnEvent stores an event.
func (p *Postgres) RecordEarnEvent(ctx context.Context, event earn.Event, source string) (earn.Event, error) {
	err := p.pool.QueryRow(ctx, `INSERT INTO earn_events (day, kind, ref, at, note, source) VALUES ($1, $2, $3, $4, $5, $6) RETURNING id`,
		event.Day, event.Kind, event.Ref, event.At, event.Note, source).Scan(&event.ID)
	return event, err
}

// TaskTarget is something a task's work happens in.
type TaskTarget struct {
	ID        int64     `json:"id"`
	TaskID    int64     `json:"task_id"`
	Kind      string    `json:"kind"`
	Value     string    `json:"value"`
	SessionID *int64    `json:"session_id,omitempty"`
	CreatedAt time.Time `json:"created_at"`
}

// TaskTargets lists the targets in force for every task.
func (p *Postgres) TaskTargets(ctx context.Context) ([]TaskTarget, error) {
	rows, err := p.pool.Query(ctx, `SELECT id, task_id, kind, value, session_id, created_at FROM task_targets WHERE removed_at IS NULL ORDER BY task_id, id LIMIT 5000`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	targets := []TaskTarget{}
	for rows.Next() {
		var target TaskTarget
		if err := rows.Scan(&target.ID, &target.TaskID, &target.Kind, &target.Value, &target.SessionID, &target.CreatedAt); err != nil {
			return nil, err
		}
		targets = append(targets, target)
	}
	return targets, rows.Err()
}

// LearnTaskTargets adds targets a task does not have yet.
func (p *Postgres) LearnTaskTargets(ctx context.Context, targets []TaskTarget) error {
	for _, target := range targets {
		if _, err := p.pool.Exec(ctx, `INSERT INTO task_targets (task_id, kind, value, session_id) VALUES ($1, $2, $3, $4) ON CONFLICT DO NOTHING`,
			target.TaskID, target.Kind, target.Value, target.SessionID); err != nil {
			return err
		}
	}
	return nil
}

// Insight is what an agent wrote about a session, day, week or month.
type Insight struct {
	ID        int64     `json:"id"`
	Scope     string    `json:"scope"`
	Key       string    `json:"key"`
	Text      string    `json:"text"`
	Author    string    `json:"author"`
	CreatedAt time.Time `json:"created_at"`
}

// SaveInsight stores an insight; the newest per scope and key is shown.
func (p *Postgres) SaveInsight(ctx context.Context, insight Insight) (Insight, error) {
	err := p.pool.QueryRow(ctx, `INSERT INTO review_insights (scope, key, text, author) VALUES ($1, $2, $3, $4) RETURNING id, created_at`,
		insight.Scope, insight.Key, insight.Text, insight.Author).Scan(&insight.ID, &insight.CreatedAt)
	return insight, err
}

// LatestInsight is the newest insight for a scope and key, or nil.
func (p *Postgres) LatestInsight(ctx context.Context, scope, key string) (*Insight, error) {
	var insight Insight
	err := p.pool.QueryRow(ctx, `SELECT id, scope, key, text, author, created_at FROM review_insights WHERE scope = $1 AND key = $2 ORDER BY id DESC LIMIT 1`,
		scope, key).Scan(&insight.ID, &insight.Scope, &insight.Key, &insight.Text, &insight.Author, &insight.CreatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	return &insight, nil
}

// EarnStore keeps goals, tasks, plans, sessions, events, task targets and
// insights. Postgres implements it.
type EarnStore interface {
	ListGoals(ctx context.Context) ([]earn.Goal, error)
	ApplyGoalChanges(ctx context.Context, changes []GoalChange, reason string) (AgentChange, []earn.Goal, error)
	ListWorkTasks(ctx context.Context) ([]earn.Task, error)
	ApplyWorkTaskChanges(ctx context.Context, changes []WorkTaskChange, reason string) (AgentChange, []earn.Task, error)
	EarnPlan(ctx context.Context, day string) (*earn.Plan, error)
	SaveEarnPlan(ctx context.Context, plan earn.Plan, reason string) (AgentChange, earn.Plan, error)
	Pomodoros(ctx context.Context, first, last string) ([]earn.Session, error)
	Pomodoro(ctx context.Context, id int64) (earn.Session, error)
	PomodoroInsights(ctx context.Context, id int64) (json.RawMessage, error)
	CreatePomodoro(ctx context.Context, s earn.Session) (earn.Session, error)
	UpdatePomodoro(ctx context.Context, id int64, u PomodoroUpdate) (earn.Session, error)
	EarnEvents(ctx context.Context, first, last string) ([]earn.Event, error)
	RecordEarnEvent(ctx context.Context, event earn.Event, source string) (earn.Event, error)
	TaskTargets(ctx context.Context) ([]TaskTarget, error)
	LearnTaskTargets(ctx context.Context, targets []TaskTarget) error
	SaveInsight(ctx context.Context, insight Insight) (Insight, error)
	LatestInsight(ctx context.Context, scope, key string) (*Insight, error)
}

var _ EarnStore = (*Postgres)(nil)

// LoadEarnInputs reads what a day is worked out from.
func LoadEarnInputs(ctx context.Context, budgets BudgetStore, earns EarnStore, config policy.Config, day string) (earn.Inputs, error) {
	in := earn.Inputs{Config: config, Day: day}
	var err error
	if in.Goals, err = earns.ListGoals(ctx); err != nil {
		return in, err
	}
	if in.Tasks, err = earns.ListWorkTasks(ctx); err != nil {
		return in, err
	}
	if in.Plan, err = earns.EarnPlan(ctx, day); err != nil {
		return in, err
	}
	if in.PrevPlan, err = earns.EarnPlan(ctx, budget.AddDays(day, -1)); err != nil {
		return in, err
	}
	if in.Sessions, err = earns.Pomodoros(ctx, day, day); err != nil {
		return in, err
	}
	if in.Events, err = earns.EarnEvents(ctx, day, day); err != nil {
		return in, err
	}
	if in.Habits, err = budgets.ListHabits(ctx); err != nil {
		return in, err
	}
	if in.HabitEvents, err = budgets.HabitEvents(ctx, day); err != nil {
		return in, err
	}
	return in, nil
}
