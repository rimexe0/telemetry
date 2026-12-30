package store

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/rimexe0/telemetry/internal/policy"
)

var ErrInvalidPolicy = errors.New("invalid policy")

type PolicyVersion struct {
	ID        int64         `json:"id"`
	Config    policy.Config `json:"config"`
	Note      string        `json:"note,omitempty"`
	CreatedAt time.Time     `json:"created_at"`
}

// LatestPolicy returns nil when the owner has not saved a policy yet.
func (p *Postgres) LatestPolicy(ctx context.Context) (*PolicyVersion, error) {
	var version PolicyVersion
	var raw []byte
	err := p.pool.QueryRow(ctx, `SELECT id, config, note, created_at FROM policy_versions ORDER BY id DESC LIMIT 1`).Scan(&version.ID, &raw, &version.Note, &version.CreatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	if err := json.Unmarshal(raw, &version.Config); err != nil {
		return nil, err
	}
	return &version, nil
}

// SavePolicy appends a new version; earlier versions stay readable. The
// outside, opening and morning rules keep their rule that looser ones wait
// for the next day, as when they are set with the blocking schedule.
func (p *Postgres) SavePolicy(ctx context.Context, config policy.Config, note string) (PolicyVersion, error) {
	// A whole policy can loosen anything, so it is refused while the
	// settings lock holds.
	if _, err := refuseIfLocked(ctx, p.pool, true); err != nil {
		return PolicyVersion{}, err
	}
	latest, err := p.LatestPolicy(ctx)
	if err != nil {
		return PolicyVersion{}, err
	}
	budgetLoosens := false
	if latest == nil && config.Budget.Enabled {
		// Switched on with the first policy: nothing before it is charged.
		since := time.Now().UTC()
		config.BudgetSince = &since
	}
	if latest != nil {
		now := time.Now().UTC()
		outside, openingRule, morning := config.OutsideAt(now), config.OpeningRuleAt(now), config.MorningAt(now)
		stored := latest.Config
		config.Outside, config.OutsideNext, config.OutsideNextFrom = stored.Outside, stored.OutsideNext, stored.OutsideNextFrom
		config.OpeningRule, config.OpeningRuleNext, config.OpeningRuleNextFrom = stored.OpeningRule, stored.OpeningRuleNext, stored.OpeningRuleNextFrom
		config.Morning, config.MorningNext, config.MorningNextFrom = stored.Morning, stored.MorningNext, stored.MorningNextFrom
		config = config.WithOutside(outside, now).WithOpeningRule(openingRule, now).WithMorning(morning, now)
		lock, bedtime, extension := config.SettingsLockAt(now), config.BedtimeAt(now), config.ExtensionRuleAt(now)
		if stored.ExtensionRuleAt(now).SwitchesOff(extension) {
			return PolicyVersion{}, fmt.Errorf("%w: %s", ErrInvalidPolicy, policy.ErrExtensionStaysOn)
		}
		config.SettingsLock, config.SettingsLockNext, config.SettingsLockNextFrom = stored.SettingsLock, stored.SettingsLockNext, stored.SettingsLockNextFrom
		config.Bedtime, config.BedtimeNext, config.BedtimeNextFrom = stored.Bedtime, stored.BedtimeNext, stored.BedtimeNextFrom
		config.Extension, config.ExtensionNext, config.ExtensionNextFrom = stored.Extension, stored.ExtensionNext, stored.ExtensionNextFrom
		config = config.WithSettingsLock(lock, now).WithBedtime(bedtime, now).WithExtensionRule(extension, now)
		postLimit := config.PostLimitAt(now)
		postsLoosen := stored.PostLimitAt(now).Looser(postLimit)
		config.PostLimit, config.PostLimitNext, config.PostLimitNextFrom = stored.PostLimit, stored.PostLimitNext, stored.PostLimitNextFrom
		config = config.WithPostLimit(postLimit, now)
		// The budget waits in the same way, and its loosening is recorded
		// below: the owner asked that it opens a loophole case (2026-11-26).
		budgetRule := config.BudgetAt(now)
		budgetLoosens = postsLoosen || stored.BudgetAt(now).Looser(budgetRule)
		config.Budget, config.BudgetNext, config.BudgetNextFrom, config.BudgetSince = stored.Budget, stored.BudgetNext, stored.BudgetNextFrom, stored.BudgetSince
		config = config.WithBudget(budgetRule, now)
		// Earned distractions too (2026-11-29).
		earnRule := config.EarnAt(now)
		budgetLoosens = budgetLoosens || stored.EarnAt(now).Looser(earnRule)
		config.Earn, config.EarnNext, config.EarnNextFrom = stored.Earn, stored.EarnNext, stored.EarnNextFrom
		config = config.WithEarn(earnRule, now)
	}
	if err := config.Normalize(); err != nil {
		return PolicyVersion{}, fmt.Errorf("%w: %s", ErrInvalidPolicy, err)
	}
	note = strings.TrimSpace(note)
	if len([]rune(note)) > maxPlanningTextRunes {
		return PolicyVersion{}, fmt.Errorf("%w: note must be at most %d characters", ErrInvalidPolicy, maxPlanningTextRunes)
	}
	raw, err := json.Marshal(config)
	if err != nil {
		return PolicyVersion{}, err
	}
	version := PolicyVersion{Config: config, Note: note}
	err = p.pool.QueryRow(ctx, `INSERT INTO policy_versions (config, note) VALUES ($1::jsonb, $2) RETURNING id, created_at`, string(raw), note).Scan(&version.ID, &version.CreatedAt)
	if err == nil && latest != nil {
		stored := latest.Config
		if (stored.ClosedByDefault && !config.ClosedByDefault) || (stored.PlanGate.FromWake && !config.PlanGate.FromWake) || len(config.Distractions) < len(stored.Distractions) ||
			len(config.Essentials) > len(stored.Essentials) || len(config.OpenAddresses) > len(stored.OpenAddresses) || budgetLoosens {
			err = noteLoosening(ctx, p.pool, LoopholeEvent{Source: "policy", What: "a whole blocking policy was saved that blocks less", Reason: note})
		}
	}
	return version, err
}
