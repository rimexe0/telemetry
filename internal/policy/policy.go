// Package policy decides, deterministically, which mode the owner is in and
// what is blocked. It has no storage or network dependency so the same rules
// can run on the server, in the simulator and in local device agents.
package policy

import (
	"encoding/json"
	"errors"
	"fmt"
	"regexp"
	"slices"
	"sort"
	"strings"
	"time"
)

const (
	ModeEmergency = "emergency"
	ModeGate      = "gate"
	ModeUrgent    = "urgent"
	ModeRecovery  = "recovery"
	ModeWork      = "work"
	ModeBreak     = "break"
	ModePlanGate  = "plan_gate"
	// ModeClosed is the ordinary state when distractions are closed by
	// default: no block is open and it is not distraction time.
	ModeClosed  = "closed"
	ModeLeisure = "leisure"

	BlockKindWork = "work"
	BlockKindFree = "free"
)

var ErrInvalidConfig = errors.New("invalid policy config")

// TargetGroup names one distraction or essential and how it appears on each
// platform. Identifiers are owner-configured; nothing is seeded.
type TargetGroup struct {
	ID              string   `json:"id"`
	Label           string   `json:"label"`
	AndroidPackages []string `json:"android_packages,omitempty"`
	MacApps         []string `json:"mac_apps,omitempty"`
	Domains         []string `json:"domains,omitempty"`
}

type PlanGateConfig struct {
	Enabled bool `json:"enabled"`
	// EndsAt is an optional local "HH:MM" after which a missing plan no
	// longer blocks anything that day.
	EndsAt string `json:"ends_at,omitempty"`
	// FromWake starts the gate when the owner wakes instead of at midnight,
	// so being up past midnight does not lock anything.
	FromWake bool `json:"from_wake,omitempty"`
	// LockAll closes everything but the essentials until the day is planned,
	// not only the distractions.
	LockAll bool `json:"lock_all,omitempty"`
	// Since is when the gate from wake was switched on. Only a wake after it
	// starts the gate, so switching it on in the middle of a day without a
	// plan locks nothing until the next morning.
	Since *time.Time `json:"since,omitempty"`
}

// Window is a daily stretch of local time, "HH:MM" to "HH:MM". An end at or
// before the start means it runs past midnight.
type Window struct {
	Start string `json:"start"`
	End   string `json:"end"`
}

type Config struct {
	Timezone         string         `json:"timezone"`
	Distractions     []TargetGroup  `json:"distractions"`
	Essentials       []TargetGroup  `json:"essentials"`
	PlanGate         PlanGateConfig `json:"plan_gate"`
	EmergencyMinutes int            `json:"emergency_minutes"`
	// ClosedByDefault closes distractions at all times except during
	// DistractionTimes, whether or not a plan exists.
	ClosedByDefault  bool     `json:"closed_by_default,omitempty"`
	DistractionTimes []Window `json:"distraction_times,omitempty"`
	// OpenAddresses are pages that stay open while their site is closed, such
	// as one music stream. Each is a host and path prefix without a scheme.
	OpenAddresses []string `json:"open_addresses,omitempty"`
	// Outside asks for time outside before distractions or everything open.
	// OutsideNext is a looser rule that applies from the local date
	// OutsideNextFrom: loosening waits for the next day.
	Outside         OutsideRule  `json:"outside,omitempty"`
	OutsideNext     *OutsideRule `json:"outside_next,omitempty"`
	OutsideNextFrom string       `json:"outside_next_from,omitempty"`
	// OpeningRule sets the wait before an opening starts, its longest
	// length and how many a day. OpeningRuleNext is a looser rule waiting
	// for its day, as with Outside.
	OpeningRule         OpeningRule  `json:"opening_rule,omitempty"`
	OpeningRuleNext     *OpeningRule `json:"opening_rule_next,omitempty"`
	OpeningRuleNextFrom string       `json:"opening_rule_next_from,omitempty"`
	// Morning holds the day shut until the printed morning code is scanned.
	Morning         MorningRule  `json:"morning,omitempty"`
	MorningNext     *MorningRule `json:"morning_next,omitempty"`
	MorningNextFrom string       `json:"morning_next_from,omitempty"`
	// SettingsLock keeps blocking from being loosened at set times.
	SettingsLock         SettingsLock  `json:"settings_lock,omitempty"`
	SettingsLockNext     *SettingsLock `json:"settings_lock_next,omitempty"`
	SettingsLockNextFrom string        `json:"settings_lock_next_from,omitempty"`
	// Bedtime locks the screens during bed hours without closing anything.
	Bedtime         Bedtime  `json:"bedtime,omitempty"`
	BedtimeNext     *Bedtime `json:"bedtime_next,omitempty"`
	BedtimeNextFrom string   `json:"bedtime_next_from,omitempty"`
	// Extension hides browsers whose extension is not running while sites
	// are blocked.
	Extension         ExtensionRule  `json:"extension,omitempty"`
	ExtensionNext     *ExtensionRule `json:"extension_next,omitempty"`
	ExtensionNextFrom string         `json:"extension_next_from,omitempty"`
	// PostLimit is how many social media posts a day the owner sees.
	PostLimit         PostLimit  `json:"post_limit,omitempty"`
	PostLimitNext     *PostLimit `json:"post_limit_next,omitempty"`
	PostLimitNextFrom string     `json:"post_limit_next_from,omitempty"`
	// Budget makes distraction time a budget earned with habits and spent at
	// a rate, with the door as the way to open outside it (2026-11-26).
	Budget         Budget  `json:"budget,omitempty"`
	BudgetNext     *Budget `json:"budget_next,omitempty"`
	BudgetNextFrom string  `json:"budget_next_from,omitempty"`
	// BudgetSince is when the budget was last switched on. Days before it
	// are never charged, so switching it on brings no debt or penalty.
	BudgetSince *time.Time `json:"budget_since,omitempty"`
	// Blocking turns enforcement on. Off (the default) is basic mode:
	// devices only track, and every decision is worked out as before but
	// closes, hides and locks nothing (owner 2026-11-30: blocking comes back
	// slowly once the flow fits). All the blocking rules are kept as they are.
	Blocking bool `json:"blocking,omitempty"`
	// Earn replaces the budget, doors, the emergency unlock and the old
	// planning while enabled (owner decision 2026-11-29).
	Earn         Earn   `json:"earn,omitempty"`
	EarnNext     *Earn  `json:"earn_next,omitempty"`
	EarnNextFrom string `json:"earn_next_from,omitempty"`
	// RuleChanged is when each rule last changed in force, by name
	// (outside, opening_rule, morning, settings_lock, bedtime, extension,
	// post_limit, budget),
	// so a quick correction is not mistaken for loosening.
	RuleChanged map[string]time.Time `json:"rule_changed,omitempty"`
	// RuleBefore is each rule as it was in force just before RuleChanged.
	// A quick correction may go back to it but never ask less than it, so
	// tightening a rule a little cannot open a window to switch it off at
	// once (2026-11-22).
	RuleBefore map[string]json.RawMessage `json:"rule_before,omitempty"`
}

// NormalizeAddress reduces a URL or address to host and path without scheme
// or "www.", the form OpenAddresses are stored and matched in.
func NormalizeAddress(value string) string {
	value = strings.TrimSpace(value)
	if index := strings.Index(value, "://"); index >= 0 {
		value = value[index+3:]
	}
	host, rest, _ := strings.Cut(value, "/")
	host = strings.TrimPrefix(strings.ToLower(host), "www.")
	if rest == "" {
		return host
	}
	return host + "/" + rest
}

// AddressOpen reports whether a page stays open under the decision's open
// addresses.
func AddressOpen(open []string, address string) bool {
	address = NormalizeAddress(address)
	for _, prefix := range open {
		if address != "" && strings.HasPrefix(address, prefix) {
			return true
		}
	}
	return false
}

// Block is a plan block reduced to what the policy needs. Work blocks
// constrain distractions while open; free blocks and finished blocks do not.
type Block struct {
	ID    int64     `json:"id"`
	Title string    `json:"title"`
	Start time.Time `json:"start"`
	End   time.Time `json:"end"`
	Kind  string    `json:"kind"`
	State string    `json:"state"`
	// HasTask is false for a focus block that only closes distractions.
	HasTask bool `json:"has_task,omitempty"`
}

type Execution struct {
	State    string `json:"state"`
	Recovery bool   `json:"recovery"`
	Title    string `json:"title,omitempty"`
}

// Gate locks everything except essentials from ActiveFrom until it is
// satisfied or Until passes. Until is mandatory so that missing or stale
// evidence can never keep a lock forever.
type Gate struct {
	ID         string    `json:"id"`
	Label      string    `json:"label"`
	ActiveFrom time.Time `json:"active_from"`
	Until      time.Time `json:"until"`
	Satisfied  bool      `json:"satisfied"`
}

type Urgent struct {
	Purpose         string    `json:"purpose"`
	AllowedGroupIDs []string  `json:"allowed_group_ids,omitempty"`
	Until           time.Time `json:"until"`
}

// Opening lifts the block on some distractions for a stated purpose until a
// time. It only removes blocks; it never closes anything.
type Opening struct {
	ID      int64  `json:"id"`
	Purpose string `json:"purpose"`
	// GroupIDs are the distraction groups opened; All opens every one.
	GroupIDs []string `json:"group_ids,omitempty"`
	All      bool     `json:"all,omitempty"`
	// From is when it starts, after the owner's wait; zero is at once.
	From  time.Time `json:"from,omitempty"`
	Until time.Time `json:"until"`
}

type Emergency struct {
	StartedAt time.Time `json:"started_at"`
	Until     time.Time `json:"until"`
}

type Facts struct {
	PlanExists bool `json:"plan_exists"`
	// PlanEmpty is a plan for the day with no blocks in it.
	PlanEmpty bool       `json:"plan_empty,omitempty"`
	PlanDate  string     `json:"plan_date,omitempty"`
	Blocks    []Block    `json:"blocks,omitempty"`
	Execution *Execution `json:"execution,omitempty"`
	Gates     []Gate     `json:"gates,omitempty"`
	Urgent    *Urgent    `json:"urgent,omitempty"`
	Openings  []Opening  `json:"openings,omitempty"`
	// WakeAt is when the owner's day started, when that is known.
	WakeAt     *time.Time `json:"wake_at,omitempty"`
	Emergency  *Emergency `json:"emergency,omitempty"`
	BreakSince *time.Time `json:"break_since,omitempty"`
	// OutsideMinutes is how long the owner has been outside today, as the
	// rule in force counts it. Unknown counts as none.
	OutsideMinutes float64 `json:"outside_minutes,omitempty"`
	// MorningScannedAt is the latest scan of the morning code.
	MorningScannedAt *time.Time `json:"morning_scanned_at,omitempty"`
	// Door is the door waiting or open, and Budget today's budget, when the
	// budget is on.
	Door   *DoorFact   `json:"door,omitempty"`
	Budget *BudgetFact `json:"budget,omitempty"`
	// Earn is the earn day's phases while earn is on.
	Earn *EarnFact `json:"earn,omitempty"`
}

type Targets struct {
	AndroidPackages []string `json:"android_packages"`
	MacApps         []string `json:"mac_apps"`
	Domains         []string `json:"domains"`
}

type Decision struct {
	At            time.Time `json:"at"`
	Mode          string    `json:"mode"`
	Reason        string    `json:"reason"`
	PolicyVersion int64     `json:"policy_version"`
	// BlockAll means everything except essentials is blocked (gates).
	BlockAll bool `json:"block_all"`
	// LockScreen asks desktops to lock the screen when someone uses them,
	// closing nothing.
	LockScreen bool `json:"lock_screen,omitempty"`
	// RequireExtensionSeconds asks desktops to hide a browser whose
	// Telemetry extension has been quiet this long; zero asks nothing.
	RequireExtensionSeconds int `json:"require_extension_seconds,omitempty"`
	// Grayscale asks devices to turn their screens grayscale (wind-down).
	Grayscale bool `json:"grayscale,omitempty"`
	// Focus asks devices to turn on their focus mode and go quiet; Rest
	// asks them to show the break screen over everything.
	Focus         bool     `json:"focus,omitempty"`
	Rest          bool     `json:"rest,omitempty"`
	BlockedGroups []string `json:"blocked_groups"`
	Blocked       Targets  `json:"blocked"`
	AlwaysAllowed Targets  `json:"always_allowed"`
	// OpenAddresses are pages that stay open although their site is blocked.
	OpenAddresses []string `json:"open_addresses,omitempty"`
	// Posts is how many social media posts the day has, while a limit is on.
	Posts *DayPosts `json:"posts,omitempty"`
	// SinglePages leaves only single posts and videos of X, Reddit and
	// YouTube open; see PostLimit.
	SinglePages bool `json:"single_pages,omitempty"`
	// HoldMinutes is how long a device that no longer hears from Telemetry
	// keeps what is closed closed; see withHold.
	HoldMinutes int      `json:"hold_minutes,omitempty"`
	Basis       []string `json:"basis"`
	Warnings    []string `json:"warnings,omitempty"`
}

var clockPattern = regexp.MustCompile(`^([01][0-9]|2[0-3]):[0-5][0-9]$`)

// Normalize fills technical defaults and validates the config.
func (c *Config) Normalize() error {
	if c.Timezone == "" {
		c.Timezone = "Europe/Istanbul"
	}
	if _, err := time.LoadLocation(c.Timezone); err != nil {
		return fmt.Errorf("%w: timezone %q is not recognised", ErrInvalidConfig, c.Timezone)
	}
	if c.EmergencyMinutes == 0 {
		c.EmergencyMinutes = 10
	}
	if c.EmergencyMinutes < 1 || c.EmergencyMinutes > 120 {
		return fmt.Errorf("%w: emergency_minutes must be between 1 and 120", ErrInvalidConfig)
	}
	if c.PlanGate.EndsAt != "" && !clockPattern.MatchString(c.PlanGate.EndsAt) {
		return fmt.Errorf("%w: plan_gate.ends_at must be HH:MM", ErrInvalidConfig)
	}
	if len(c.DistractionTimes) > 20 {
		return fmt.Errorf("%w: at most 20 distraction times are supported", ErrInvalidConfig)
	}
	for _, window := range c.DistractionTimes {
		if !clockPattern.MatchString(window.Start) || !clockPattern.MatchString(window.End) || window.Start == window.End {
			return fmt.Errorf("%w: a distraction time needs a start and a different end as HH:MM", ErrInvalidConfig)
		}
	}
	if len(c.OpenAddresses) > 50 {
		return fmt.Errorf("%w: at most 50 open addresses are supported", ErrInvalidConfig)
	}
	for i, address := range c.OpenAddresses {
		address = NormalizeAddress(address)
		// A bare site would open the whole site; that is what labels are for.
		if !strings.Contains(address, "/") || len(address) > 300 || strings.ContainsAny(address, " \t") {
			return fmt.Errorf("%w: open address %q must be a page address such as youtube.com/watch?v=...", ErrInvalidConfig, c.OpenAddresses[i])
		}
		c.OpenAddresses[i] = address
	}
	total := 0
	for _, list := range [][]TargetGroup{c.Distractions, c.Essentials} {
		// An id may appear in both lists; the essential entry wins at runtime
		// and the decision reports the conflict.
		seen := map[string]bool{}
		total += len(list)
		for i := range list {
			group := &list[i]
			group.ID = strings.TrimSpace(group.ID)
			if group.ID == "" || len(group.ID) > 64 {
				return fmt.Errorf("%w: every target group needs an id of at most 64 characters", ErrInvalidConfig)
			}
			if seen[group.ID] {
				return fmt.Errorf("%w: target group id %q is used twice", ErrInvalidConfig, group.ID)
			}
			seen[group.ID] = true
			for j, domain := range group.Domains {
				domain = strings.TrimPrefix(strings.ToLower(strings.TrimSpace(domain)), ".")
				if domain == "" || strings.ContainsAny(domain, "/:@ ") {
					return fmt.Errorf("%w: group %q domain %q must be a host name", ErrInvalidConfig, group.ID, group.Domains[j])
				}
				group.Domains[j] = domain
			}
		}
	}
	if total > 500 {
		return fmt.Errorf("%w: at most 500 target groups are supported", ErrInvalidConfig)
	}
	if err := c.Outside.Normalize(); err != nil {
		return err
	}
	if c.OutsideNext != nil {
		if err := c.OutsideNext.Normalize(); err != nil {
			return err
		}
	}
	for _, rule := range []*OpeningRule{&c.OpeningRule, c.OpeningRuleNext} {
		if rule != nil {
			if err := rule.Normalize(); err != nil {
				return err
			}
		}
	}
	for _, rule := range []*SettingsLock{&c.SettingsLock, c.SettingsLockNext} {
		if rule != nil {
			if err := rule.Normalize(); err != nil {
				return err
			}
		}
	}
	for _, rule := range []*ExtensionRule{&c.Extension, c.ExtensionNext} {
		if rule != nil {
			if err := rule.Normalize(); err != nil {
				return err
			}
		}
	}
	for _, rule := range []*PostLimit{&c.PostLimit, c.PostLimitNext} {
		if rule != nil {
			if err := rule.Normalize(); err != nil {
				return err
			}
		}
	}
	for _, rule := range []*Bedtime{&c.Bedtime, c.BedtimeNext} {
		if rule != nil {
			if err := rule.Normalize(); err != nil {
				return err
			}
		}
	}
	for _, rule := range []*MorningRule{&c.Morning, c.MorningNext} {
		if rule != nil {
			if err := rule.Normalize(); err != nil {
				return err
			}
		}
	}
	for _, rule := range []*Earn{&c.Earn, c.EarnNext} {
		if rule != nil {
			if err := rule.Normalize(); err != nil {
				return err
			}
		}
	}
	for _, rule := range []*Budget{&c.Budget, c.BudgetNext} {
		if rule == nil {
			continue
		}
		if err := rule.Normalize(); err != nil {
			return err
		}
		// The distraction times are the 1x hours; without closed by default
		// nothing would be closed for the budget to open.
		if rule.Enabled && !c.ClosedByDefault {
			return fmt.Errorf("%w: the budget needs closed_by_default on", ErrInvalidConfig)
		}
	}
	return nil
}

// Validate rejects facts that could lock the owner without a bound.
func (f Facts) Validate() error {
	for _, gate := range f.Gates {
		if gate.Until.IsZero() || !gate.Until.After(gate.ActiveFrom) {
			return fmt.Errorf("gate %q needs an end after its start so missing evidence cannot lock indefinitely", gate.ID)
		}
	}
	if f.Urgent != nil && f.Urgent.Until.IsZero() {
		return errors.New("urgent purpose needs an expiry")
	}
	if f.Emergency != nil && !f.Emergency.Until.After(f.Emergency.StartedAt) {
		return errors.New("emergency needs an end after its start")
	}
	return nil
}

// Evaluate returns the decision at one instant: the decision the plan and
// the schedule give, with the owner's current openings lifted from it.
func Evaluate(config Config, version int64, facts Facts, at time.Time) Decision {
	return withHold(config, withPostLimit(config, withGrayscale(config, withExtension(config, evaluateOpened(config, version, facts, at), at), at), at), at)
}

// ObserveOnly is basic mode, applied where decisions are sent to devices.
// With blocking off the decision keeps its mode, so the panel can still say
// what the rules would do, but nothing is closed, hidden, locked or turned
// grey and no extension is required.
// A break's rest screen stays: it is only shown while earning is on, which
// the owner switches on themselves.
func ObserveOnly(config Config, decision Decision) Decision {
	if config.Blocking {
		return decision
	}
	decision.BlockAll, decision.LockScreen, decision.Grayscale = false, false, false
	decision.RequireExtensionSeconds = 0
	decision.BlockedGroups = []string{}
	decision.Blocked = emptyTargets()
	decision.OpenAddresses = nil
	decision.Posts, decision.SinglePages, decision.HoldMinutes = nil, false, 0
	if !decision.Rest {
		// The rules' own reason says what is closed; here nothing is.
		decision.Reason = "Basic mode: tracking only. Nothing is blocked."
	}
	decision.Basis = append(decision.Basis, "basic_mode")
	return decision
}

func evaluateOpened(config Config, version int64, facts Facts, at time.Time) Decision {
	decision := evaluate(config, version, facts, at)
	// Gates and emergencies are not touched by openings, and the outside
	// rule only when the owner allowed it.
	// Bedtime closes only distractions now, but openings still don't lift it,
	// as when it locked the screens.
	if decision.BlockAll || decision.Mode == ModeBedtime || len(decision.BlockedGroups) == 0 || (decision.Mode == ModeOutside && !config.OutsideAt(at).AllowOpenings) {
		return decision
	}
	location, err := time.LoadLocation(config.Timezone)
	if err != nil {
		location = time.UTC
	}
	for _, opening := range facts.Openings {
		if at.Before(opening.From) || !at.Before(opening.Until) {
			continue
		}
		opened := map[string]bool{}
		for _, id := range opening.GroupIDs {
			opened[id] = true
		}
		kept := []string{}
		for _, id := range decision.BlockedGroups {
			if !opening.All && !opened[id] {
				kept = append(kept, id)
			}
		}
		if len(kept) == len(decision.BlockedGroups) {
			continue
		}
		decision.BlockedGroups = kept
		decision.Blocked = subtract(expand(config.Distractions, kept), decision.AlwaysAllowed)
		if len(kept) == 0 {
			decision.Blocked = emptyTargets()
		}
		decision.Reason += " Opened until " + opening.Until.In(location).Format("15:04") + " for: " + opening.Purpose + "."
		decision.Basis = append(decision.Basis, fmt.Sprintf("opening:%d", opening.ID))
	}
	return decision
}

func evaluate(config Config, version int64, facts Facts, at time.Time) Decision {
	location, err := time.LoadLocation(config.Timezone)
	if err != nil {
		location = time.UTC
	}
	decision := Decision{At: at.UTC(), PolicyVersion: version, BlockedGroups: []string{}, Basis: []string{}}
	essential := map[string]bool{}
	for _, group := range config.Essentials {
		essential[group.ID] = true
	}
	decision.AlwaysAllowed = expand(config.Essentials, nil)
	blockDistractions := func(except map[string]bool) {
		for _, group := range config.Distractions {
			switch {
			case essential[group.ID]:
				decision.Warnings = append(decision.Warnings, fmt.Sprintf("%s is listed as essential and is not blocked", group.ID))
			case except[group.ID]:
			default:
				decision.BlockedGroups = append(decision.BlockedGroups, group.ID)
			}
		}
		decision.Blocked = expand(config.Distractions, decision.BlockedGroups)
		decision.Blocked = subtract(decision.Blocked, decision.AlwaysAllowed)
		decision.OpenAddresses = config.OpenAddresses
	}
	// clock names a time for the owner: the day is said when it is not today.
	clock := func(t time.Time) string {
		local, today := t.In(location), at.In(location)
		switch days := int(time.Date(local.Year(), local.Month(), local.Day(), 0, 0, 0, 0, time.UTC).Sub(
			time.Date(today.Year(), today.Month(), today.Day(), 0, 0, 0, 0, time.UTC)).Hours() / 24); days {
		case 0:
			return local.Format("15:04")
		case 1:
			return "tomorrow " + local.Format("15:04")
		default:
			return local.Format("Mon 15:04")
		}
	}

	if emergency := facts.Emergency; emergency != nil && !at.Before(emergency.StartedAt) && at.Before(emergency.Until) {
		decision.Mode = ModeEmergency
		decision.Reason = "Emergency unlock until " + clock(emergency.Until) + "."
		decision.Basis = append(decision.Basis, "emergency")
		decision.Blocked = emptyTargets()
		return decision
	}
	// The door is the agreed way out, so like the emergency unlock it opens
	// through bedtime and every hold.
	if door := facts.Door; door != nil && !at.Before(door.OpensAt) && at.Before(door.EndsAt) {
		decision.Mode = ModeDoor
		decision.Reason = "Opened through the door until " + clock(door.EndsAt) + "."
		decision.Basis = append(decision.Basis, fmt.Sprintf("door:%d", door.ID))
		decision.Blocked = emptyTargets()
		return decision
	}
	if end, in := bedtimeEnd(config.BedtimeAt(at), location, at); in {
		// Bedtime closes distractions only; the rest of every device stays
		// usable (owner 2026-11-30, after an authenticator app was locked
		// away at night: "only block distractions").
		decision.Mode = ModeBedtime
		decision.Reason = "Bedtime until " + clock(end) + ". Distractions are closed."
		decision.Basis = append(decision.Basis, "bedtime")
		blockDistractions(nil)
		return decision
	}
	earnOn := config.EarnAt(at).Enabled
	if earnOn {
		if phase := facts.Earn.phaseAt(at); phase.Kind == EarnBreak {
			decision.Mode = ModeBreak
			decision.BlockAll = len(config.Essentials) > 0
			decision.Rest, decision.Focus = true, phase.Focus
			decision.Reason = "Break until " + clock(phase.To) + ". Rest away from screens."
			decision.Basis = append(decision.Basis, "earn:break")
			blockDistractions(nil)
			return decision
		}
	}
	for _, gate := range facts.Gates {
		if gate.Satisfied || at.Before(gate.ActiveFrom) || !at.Before(gate.Until) {
			continue
		}
		decision.Mode = ModeGate
		decision.BlockAll = true
		decision.Reason = fmt.Sprintf("%s. Calls and essentials stay available. Unlocks when done, at the latest %s.", gate.Label, clock(gate.Until))
		decision.Basis = append(decision.Basis, "gate:"+gate.ID)
		blockDistractions(nil)
		return decision
	}
	if urgent := facts.Urgent; urgent != nil && at.Before(urgent.Until) {
		allowed := map[string]bool{}
		for _, id := range urgent.AllowedGroupIDs {
			allowed[id] = true
		}
		decision.Mode = ModeUrgent
		decision.Reason = "Urgent: " + urgent.Purpose + " (until " + clock(urgent.Until) + "). Only what this needs is opened up."
		decision.Basis = append(decision.Basis, "urgent")
		blockDistractions(allowed)
		return decision
	}
	if rule := config.MorningAt(at); morningHolds(rule, facts, location, at) {
		decision.Mode = ModeMorning
		// With no essentials there would be no way left to reach anyone.
		decision.BlockAll = rule.LockAll && len(config.Essentials) > 0
		decision.Reason = "Scan the morning code to open the day. It opens at " + rule.Until + " at the latest."
		decision.Basis = append(decision.Basis, "morning")
		blockDistractions(nil)
		return decision
	}
	if earnOn {
		if rule := config.OutsideAt(at); outsideHolds(rule, facts, location, at) {
			decision.Mode = ModeOutside
			decision.BlockAll = slices.Contains(rule.Holds, HoldLock) && len(config.Essentials) > 0
			decision.Reason = fmt.Sprintf("Go outside first: %d of %d minutes today.", int(facts.OutsideMinutes), rule.Minutes)
			decision.Basis = append(decision.Basis, "outside")
			blockDistractions(nil)
			return decision
		}
		phase := facts.Earn.phaseAt(at)
		decision.Focus = phase.Focus
		switch phase.Kind {
		case EarnWork, EarnWindDown:
			decision.Mode = ModeWork
			title := phase.Title
			if title == "" {
				title = "your task"
			}
			decision.Reason = "Working on " + title + " until " + clock(phase.To) + "."
			decision.Basis = append(decision.Basis, "earn:"+phase.Kind)
			blockDistractions(nil)
		case EarnOpen:
			decision.Mode = ModeLeisure
			decision.Reason = "Earned time until " + clock(phase.To) + "."
			decision.Grayscale = decision.Grayscale || phase.Grayscale
			decision.Basis = append(decision.Basis, "earn:open")
			decision.Blocked = emptyTargets()
		case EarnFree:
			decision.Mode = ModeLeisure
			decision.Reason = "Everything planned is done. Free time."
			decision.Grayscale = decision.Grayscale || phase.Grayscale
			decision.Basis = append(decision.Basis, "earn:free")
			decision.Blocked = emptyTargets()
		default:
			decision.Mode = ModeClosed
			decision.Reason = earnReasonClosed(facts.Earn)
			decision.Basis = append(decision.Basis, "earn:closed")
			blockDistractions(nil)
		}
		return decision
	}
	if execution := facts.Execution; execution != nil && execution.Recovery {
		decision.Mode = ModeRecovery
		decision.Reason = "Offline recovery: step away from screens. Distractions stay closed."
		decision.Basis = append(decision.Basis, "execution:recovery")
		blockDistractions(nil)
		return decision
	}
	if block := openWorkBlock(facts.Blocks, at); block != nil || executionActive(facts.Execution) {
		decision.Mode = ModeWork
		title := ""
		if block != nil {
			title = block.Title
			decision.Basis = append(decision.Basis, fmt.Sprintf("plan_block:%d", block.ID))
		}
		if facts.Execution != nil && executionActive(facts.Execution) {
			decision.Basis = append(decision.Basis, "execution:"+facts.Execution.State)
			if title == "" {
				title = facts.Execution.Title
			}
		}
		if title == "" {
			title = "your current task"
		}
		if facts.BreakSince != nil && !at.Before(*facts.BreakSince) {
			decision.Mode = ModeBreak
			decision.Reason = "Break from " + title + ". Rest away from the feed; it stays closed."
		} else {
			decision.Reason = "Working on " + title + "."
			if block != nil {
				decision.Reason += " Until " + clock(block.End) + "."
			}
		}
		blockDistractions(nil)
		return decision
	}
	if config.PlanGate.Enabled && !facts.PlanExists && !planGateEnded(config, location, at) && planGateStarted(config, facts, location, at) {
		decision.Mode = ModePlanGate
		// With no essentials there would be no way left to plan the day.
		decision.BlockAll = config.PlanGate.LockAll && len(config.Essentials) > 0
		decision.Reason = "No plan for today yet. Plan your day to open everything up."
		decision.Basis = append(decision.Basis, "plan_gate")
		blockDistractions(nil)
		return decision
	}
	if rule := config.OutsideAt(at); outsideHolds(rule, facts, location, at) {
		decision.Mode = ModeOutside
		decision.BlockAll = slices.Contains(rule.Holds, HoldLock) && len(config.Essentials) > 0
		decision.Reason = fmt.Sprintf("Go outside first: %d of %d minutes today.", int(facts.OutsideMinutes), rule.Minutes)
		if rule.Until != "" {
			decision.Reason += " It opens at " + rule.Until + " at the latest."
		}
		decision.Basis = append(decision.Basis, "outside")
		blockDistractions(nil)
		return decision
	}
	if config.ClosedByDefault {
		if end, open := distractionTime(config, location, at); open {
			if budgetUsed(config, facts, at) {
				decision.Mode = ModeBudgetUsed
				decision.Reason = "Today's distraction time is used up."
				decision.Basis = append(decision.Basis, "budget")
				blockDistractions(nil)
				return decision
			}
			decision.Mode = ModeLeisure
			decision.Reason = "Distraction time until " + clock(end) + "."
			decision.Basis = append(decision.Basis, "distraction_time")
			decision.Blocked = emptyTargets()
			return decision
		}
		decision.Mode = ModeClosed
		decision.Reason = "Distractions are closed."
		if next, ok := nextDistractionTime(config, location, at); ok {
			decision.Reason += " Distraction time starts at " + clock(next) + "."
		}
		decision.Basis = append(decision.Basis, "closed_by_default")
		blockDistractions(nil)
		return decision
	}
	// A day with nothing planned keeps distractions closed: saying there is
	// no plan does not open them (owner request 2026-10-30).
	// The plan gate's own end, when the owner set one, still frees the day.
	if (!facts.PlanExists || facts.PlanEmpty) && !(config.PlanGate.Enabled && planGateEnded(config, location, at)) {
		decision.Mode = ModeClosed
		decision.Reason = "Nothing is planned today, so distractions stay closed."
		decision.Basis = append(decision.Basis, "no_plan")
		blockDistractions(nil)
		return decision
	}
	decision.Mode = ModeLeisure
	decision.Reason = "Free time. Nothing is blocked."
	decision.Blocked = emptyTargets()
	return decision
}

// DistractionTime reports whether at falls inside one of the owner's daily
// distraction times.
func DistractionTime(config Config, at time.Time) bool {
	location, err := time.LoadLocation(config.Timezone)
	if err != nil {
		location = time.UTC
	}
	for _, bound := range windowBounds(config, location, at) {
		if !at.Before(bound[0]) && at.Before(bound[1]) {
			return true
		}
	}
	return false
}

// windowBounds returns every start and end of the distraction times on the
// local days around at.
func windowBounds(config Config, location *time.Location, at time.Time) [][2]time.Time {
	bounds := [][2]time.Time{}
	local := at.In(location)
	for offset := -1; offset <= 1; offset++ {
		day := local.AddDate(0, 0, offset).Format("2006-01-02")
		for _, window := range config.DistractionTimes {
			start, err := time.ParseInLocation("2006-01-02 15:04", day+" "+window.Start, location)
			if err != nil {
				continue
			}
			end, err := time.ParseInLocation("2006-01-02 15:04", day+" "+window.End, location)
			if err != nil {
				continue
			}
			if !end.After(start) {
				end = end.AddDate(0, 0, 1)
			}
			bounds = append(bounds, [2]time.Time{start, end})
		}
	}
	return bounds
}

// distractionTime reports whether at is inside a distraction time and when
// that time ends.
func distractionTime(config Config, location *time.Location, at time.Time) (time.Time, bool) {
	for _, bound := range windowBounds(config, location, at) {
		if !at.Before(bound[0]) && at.Before(bound[1]) {
			return bound[1], true
		}
	}
	return time.Time{}, false
}

func nextDistractionTime(config Config, location *time.Location, at time.Time) (time.Time, bool) {
	var next time.Time
	for _, bound := range windowBounds(config, location, at) {
		if bound[0].After(at) && (next.IsZero() || bound[0].Before(next)) {
			next = bound[0]
		}
	}
	return next, !next.IsZero()
}

func openWorkBlock(blocks []Block, at time.Time) *Block {
	for i := range blocks {
		block := &blocks[i]
		if block.Kind != BlockKindWork || at.Before(block.Start) || !at.Before(block.End) {
			continue
		}
		switch block.State {
		case "done", "skipped", "switched":
			continue
		}
		return block
	}
	return nil
}

func executionActive(execution *Execution) bool {
	return execution != nil && (execution.State == "active" || execution.State == "waiting_external")
}

// planGateStarted reports whether the gate applies yet. From wake, it starts
// when the owner woke today; with no known wake it does not start, because
// missing evidence must not lock anything.
func planGateStarted(config Config, facts Facts, location *time.Location, at time.Time) bool {
	if !config.PlanGate.FromWake {
		return true
	}
	if facts.WakeAt == nil || at.Before(*facts.WakeAt) {
		return false
	}
	if since := config.PlanGate.Since; since != nil && facts.WakeAt.Before(*since) {
		return false
	}
	return facts.WakeAt.In(location).Format("2006-01-02") == at.In(location).Format("2006-01-02")
}

func planGateEnded(config Config, location *time.Location, at time.Time) bool {
	if config.PlanGate.EndsAt == "" {
		return false
	}
	local := at.In(location)
	return local.Format("15:04") >= config.PlanGate.EndsAt
}

func emptyTargets() Targets {
	return Targets{AndroidPackages: []string{}, MacApps: []string{}, Domains: []string{}}
}

func expand(groups []TargetGroup, only []string) Targets {
	include := map[string]bool{}
	for _, id := range only {
		include[id] = true
	}
	result := emptyTargets()
	for _, group := range groups {
		if only != nil && !include[group.ID] {
			continue
		}
		result.AndroidPackages = append(result.AndroidPackages, group.AndroidPackages...)
		result.MacApps = append(result.MacApps, group.MacApps...)
		result.Domains = append(result.Domains, group.Domains...)
	}
	result.AndroidPackages = uniqueSorted(result.AndroidPackages)
	result.MacApps = uniqueSorted(result.MacApps)
	result.Domains = uniqueSorted(result.Domains)
	return result
}

// subtract removes identifiers that are also essential, so an identifier that
// appears in both lists is never blocked.
func subtract(blocked, allowed Targets) Targets {
	filter := func(values, remove []string) []string {
		drop := map[string]bool{}
		for _, value := range remove {
			drop[value] = true
		}
		out := []string{}
		for _, value := range values {
			if !drop[value] {
				out = append(out, value)
			}
		}
		return out
	}
	return Targets{
		AndroidPackages: filter(blocked.AndroidPackages, allowed.AndroidPackages),
		MacApps:         filter(blocked.MacApps, allowed.MacApps),
		Domains:         filter(blocked.Domains, allowed.Domains),
	}
}

func uniqueSorted(values []string) []string {
	seen := map[string]bool{}
	out := []string{}
	for _, value := range values {
		value = strings.TrimSpace(value)
		if value != "" && !seen[value] {
			seen[value] = true
			out = append(out, value)
		}
	}
	sort.Strings(out)
	return out
}

// ObserveTimeline is ObserveOnly for every segment of a timeline.
func ObserveTimeline(config Config, segments []Segment) []Segment {
	if config.Blocking {
		return segments
	}
	out := make([]Segment, len(segments))
	for i, segment := range segments {
		segment.Decision = ObserveOnly(config, segment.Decision)
		out[i] = segment
	}
	return out
}
