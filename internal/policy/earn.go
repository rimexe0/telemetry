package policy

import (
	"fmt"
	"strconv"
	"strings"
	"time"
)

// Earned distractions and pomodoro sessions (owner decision 2026-11-29, see
// tasks-and-pomodoro.md). Distractions start every day closed and are earned
// by work on the day's tasks and by the owner's habits. Work runs in
// pomodoros; every session is followed by a break that is real rest.

// Earn phases, as given in EarnFact.
const (
	EarnWork     = "work"
	EarnWindDown = "wind_down"
	EarnBreak    = "break"
	// EarnOpen is a window or free session: distractions are open.
	EarnOpen = "open"
	// EarnFree is free mode with no session running: everything planned is
	// done, so distractions are open.
	EarnFree = "free"
	// EarnClosed is the rest of the day.
	EarnClosed = "closed"
)

// Item kinds for required items and unlock rules.
const (
	EarnItemHabit = "habit"
	EarnItemGroup = "group"
	EarnItemTask  = "task"
)

// EarnItem names a habit (by id), a habit group (by name) or a task (by id).
type EarnItem struct {
	Kind string `json:"kind"`
	ID   string `json:"id"`
}

// Key is a stable key for comparing items.
func (i EarnItem) Key() string { return i.Kind + ":" + i.ID }

// EarnRule puts Minutes in the bank when its item is done that day.
type EarnRule struct {
	Item      EarnItem `json:"item"`
	Minutes   int      `json:"minutes"`
	Grayscale bool     `json:"grayscale,omitempty"`
	// Until is a local HH:MM after which the rule's minutes not spent are
	// gone.
	Until string `json:"until,omitempty"`
}

// Earn is the owner's earned-distraction and pomodoro settings. Zero numbers
// take the defaults the owner accepted (Filled); nothing about the owner's
// habits or tasks is seeded.
type Earn struct {
	Enabled          bool       `json:"enabled"`
	WorkMinutes      int        `json:"work_minutes,omitempty"`
	BreakMinutes     int        `json:"break_minutes,omitempty"`
	LongBreakMinutes int        `json:"long_break_minutes,omitempty"`
	LongBreakEvery   int        `json:"long_break_every,omitempty"`
	FreeMinutes      int        `json:"free_minutes,omitempty"`
	FreeBreakMinutes int        `json:"free_break_minutes,omitempty"`
	WindDownMinutes  int        `json:"wind_down_minutes,omitempty"`
	WindowMinutes    int        `json:"window_minutes,omitempty"`
	Required         []EarnItem `json:"required,omitempty"`
	Rules            []EarnRule `json:"rules,omitempty"`
	Recovery         []string   `json:"recovery,omitempty"`
	RecoveryMinutes  int        `json:"recovery_minutes,omitempty"`
}

// Filled is the settings with every zero number replaced by its default.
func (e Earn) Filled() Earn {
	def := func(value *int, fallback int) {
		if *value == 0 {
			*value = fallback
		}
	}
	def(&e.WorkMinutes, 25)
	def(&e.BreakMinutes, 5)
	def(&e.LongBreakMinutes, 15)
	def(&e.LongBreakEvery, 4)
	def(&e.FreeMinutes, e.WorkMinutes)
	def(&e.FreeBreakMinutes, e.BreakMinutes)
	def(&e.WindDownMinutes, 2)
	def(&e.WindowMinutes, max(1, e.WorkMinutes/2))
	def(&e.RecoveryMinutes, max(1, e.WindowMinutes/2))
	if e.Required == nil {
		e.Required = []EarnItem{}
	}
	if e.Rules == nil {
		e.Rules = []EarnRule{}
	}
	if e.Recovery == nil {
		e.Recovery = []string{}
	}
	return e
}

func validClock(value string) bool {
	_, err := time.Parse("15:04", value)
	return err == nil
}

func (i EarnItem) normalize() (EarnItem, error) {
	i.Kind, i.ID = strings.TrimSpace(i.Kind), strings.TrimSpace(i.ID)
	switch i.Kind {
	case EarnItemHabit, EarnItemTask:
		if id, err := strconv.ParseInt(i.ID, 10, 64); err != nil || id < 1 {
			return i, fmt.Errorf("%w: a %s item needs a numeric id", ErrInvalidConfig, i.Kind)
		}
	case EarnItemGroup:
		if i.ID == "" || len(i.ID) > 80 {
			return i, fmt.Errorf("%w: a group item needs the group's name", ErrInvalidConfig)
		}
	default:
		return i, fmt.Errorf("%w: an item's kind is habit, group or task", ErrInvalidConfig)
	}
	return i, nil
}

// Normalize validates the settings and tidies items. A disabled rule is
// checked too, so it can be switched on as it is.
func (e *Earn) Normalize() error {
	f := e.Filled()
	between := func(value, low, high int) bool { return value >= low && value <= high }
	switch {
	case !between(f.WorkMinutes, 5, 180):
		return fmt.Errorf("%w: earn.work_minutes must be between 5 and 180", ErrInvalidConfig)
	case !between(f.BreakMinutes, 1, 60) || !between(f.LongBreakMinutes, 1, 120) || !between(f.FreeBreakMinutes, 1, 60):
		return fmt.Errorf("%w: earn breaks must be between 1 and 60 minutes (long breaks 120)", ErrInvalidConfig)
	case !between(f.LongBreakEvery, 1, 20):
		return fmt.Errorf("%w: earn.long_break_every must be between 1 and 20", ErrInvalidConfig)
	case !between(f.FreeMinutes, 5, 180):
		return fmt.Errorf("%w: earn.free_minutes must be between 5 and 180", ErrInvalidConfig)
	case !between(f.WindDownMinutes, 1, f.WorkMinutes/2):
		return fmt.Errorf("%w: earn.wind_down_minutes must be between 1 and half of work_minutes", ErrInvalidConfig)
	case !between(f.WindowMinutes, 1, 180) || !between(f.RecoveryMinutes, 1, 180):
		return fmt.Errorf("%w: earn window and recovery minutes must be between 1 and 180", ErrInvalidConfig)
	case len(f.Required) > 50 || len(f.Rules) > 100 || len(f.Recovery) > 30:
		return fmt.Errorf("%w: too many earn items", ErrInvalidConfig)
	}
	for i := range e.Required {
		item, err := e.Required[i].normalize()
		if err != nil {
			return err
		}
		e.Required[i] = item
	}
	for i := range e.Rules {
		item, err := e.Rules[i].Item.normalize()
		if err != nil {
			return err
		}
		e.Rules[i].Item = item
		if !between(e.Rules[i].Minutes, 1, 180) {
			return fmt.Errorf("%w: an unlock rule gives between 1 and 180 minutes", ErrInvalidConfig)
		}
		if e.Rules[i].Until != "" && !validClock(e.Rules[i].Until) {
			return fmt.Errorf("%w: an unlock rule's until is HH:MM", ErrInvalidConfig)
		}
	}
	for i, item := range e.Recovery {
		item = strings.TrimSpace(item)
		if item == "" || len(item) > 80 {
			return fmt.Errorf("%w: a calm thing needs a short name", ErrInvalidConfig)
		}
		e.Recovery[i] = item
	}
	return nil
}

// Looser reports whether next asks less of the owner: switched off, shorter
// work, a longer free stretch, a shorter break of any kind (breaks are
// sacred), fewer long breaks, more window or recovery minutes, fewer required
// items, or a rule or calm thing that gives more.
func (e Earn) Looser(next Earn) bool {
	if !e.Enabled {
		return false
	}
	if !next.Enabled {
		return true
	}
	a, b := e.Filled(), next.Filled()
	if b.WorkMinutes < a.WorkMinutes || b.FreeMinutes > a.FreeMinutes ||
		b.BreakMinutes < a.BreakMinutes || b.LongBreakMinutes < a.LongBreakMinutes || b.FreeBreakMinutes < a.FreeBreakMinutes ||
		b.LongBreakEvery > a.LongBreakEvery || b.WindowMinutes > a.WindowMinutes || b.RecoveryMinutes > a.RecoveryMinutes {
		return true
	}
	required := map[string]bool{}
	for _, item := range b.Required {
		required[item.Key()] = true
	}
	for _, item := range a.Required {
		if !required[item.Key()] {
			return true
		}
	}
	// "Any one habit" is what an empty list asks; a list that is not empty
	// asks for its items, which is not looser.
	rules := map[string]EarnRule{}
	for _, rule := range a.Rules {
		rules[rule.Item.Key()] = rule
	}
	for _, rule := range b.Rules {
		before, ok := rules[rule.Item.Key()]
		if !ok || rule.Minutes > before.Minutes || (before.Grayscale && !rule.Grayscale) ||
			(before.Until != "" && (rule.Until == "" || rule.Until > before.Until)) {
			return true
		}
	}
	calm := map[string]bool{}
	for _, item := range a.Recovery {
		calm[strings.ToLower(item)] = true
	}
	for _, item := range b.Recovery {
		if !calm[strings.ToLower(item)] {
			return true
		}
	}
	return false
}

// EarnAt is the earn settings in force at an instant.
func (c Config) EarnAt(at time.Time) Earn {
	return ruleAt(c.Timezone, c.Earn, c.EarnNext, c.EarnNextFrom, at)
}

// WithEarn sets the earn settings as of now; looser ones wait for the next
// day (see NextDay).
func (c Config) WithEarn(next Earn, now time.Time) Config {
	c.Earn, c.EarnNext, c.EarnNextFrom = withRule(c.Timezone, c.Earn, c.EarnNext, c.EarnNextFrom, next, Earn.Looser, now, c.NextDay(now))
	return c
}

// EarnPhase is one stretch of the earn day the decision follows.
type EarnPhase struct {
	From time.Time `json:"from"`
	To   time.Time `json:"to"`
	Kind string    `json:"kind"`
	// Title is the task worked on, for the reason.
	Title     string `json:"title,omitempty"`
	Grayscale bool   `json:"grayscale,omitempty"`
	Focus     bool   `json:"focus,omitempty"`
}

// EarnFact is what the decision needs of the earn day: the running
// session's phases, then After until DayEnd. Past DayEnd it is closed.
type EarnFact struct {
	Phases []EarnPhase `json:"phases,omitempty"`
	// After is EarnFree or EarnClosed.
	After       string `json:"after"`
	AfterFocus  bool   `json:"after_focus,omitempty"`
	AfterReason string `json:"after_reason,omitempty"`
	// AfterGrayscale applies to free mode on a dead day (free never comes
	// then, kept for completeness).
	AfterGrayscale bool      `json:"after_grayscale,omitempty"`
	DayEnd         time.Time `json:"day_end"`
}

// phaseAt is the earn phase covering at.
func (f *EarnFact) phaseAt(at time.Time) EarnPhase {
	if f == nil {
		return EarnPhase{Kind: EarnClosed}
	}
	for _, phase := range f.Phases {
		if !at.Before(phase.From) && at.Before(phase.To) {
			return phase
		}
	}
	if !f.DayEnd.IsZero() && !at.Before(f.DayEnd) {
		return EarnPhase{Kind: EarnClosed}
	}
	return EarnPhase{Kind: f.After, Focus: f.AfterFocus, Grayscale: f.AfterGrayscale}
}

func earnReasonClosed(fact *EarnFact) string {
	if fact != nil && fact.AfterReason != "" {
		return fact.AfterReason
	}
	return "Distractions are closed. Work on today's tasks to earn time."
}
