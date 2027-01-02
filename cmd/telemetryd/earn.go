package main

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"math"
	"os/exec"
	"sort"
	"strings"
	"time"

	"github.com/rimexe0/telemetry/internal/activity"
	"github.com/rimexe0/telemetry/internal/budget"
	"github.com/rimexe0/telemetry/internal/httpapi"
	"github.com/rimexe0/telemetry/internal/store"
)

// runEarn advances the earn day every minute: a half pomodoro the owner
// keeps working in becomes a full one, and free time with distraction use
// starts a free session (tasks-and-pomodoro.md).
func runEarn(ctx context.Context, server *httpapi.Server) {
	go func() {
		// Keep device answers fast: their slow parts stay cached.
		warm := time.NewTicker(10 * time.Second)
		defer warm.Stop()
		for {
			if err := server.Warm(ctx); err != nil && ctx.Err() == nil {
				log.Printf("warm: %v", err)
			}
			select {
			case <-ctx.Done():
				return
			case <-warm.C:
			}
		}
	}()
	ticker := time.NewTicker(30 * time.Second)
	defer ticker.Stop()
	for {
		if err := server.AdvanceEarn(ctx, time.Now().UTC()); err != nil {
			log.Printf("earn: %v", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

// labelCheckMinutes is the least time on an unlabelled app or site that is
// shown to the nightly label check.
const labelCheckMinutes = 5

// runLabelCheck asks the judge once a day which of the day before's
// unlabelled apps and sites are distractions and proposes them. Nothing closes
// before the owner's yes (owner decision 2027-01-02, which replaces the one of
// 2026-11-29: the check had closed their music player, their browser, their
// own site and the one game they play). What they turned down, or have not
// answered yet, is not proposed again.
func runLabelCheck(ctx context.Context, database *store.Postgres, command []string) {
	if len(command) == 0 {
		return
	}
	ticker := time.NewTicker(time.Hour)
	defer ticker.Stop()
	for {
		if err := checkLabels(ctx, database, command, time.Now().UTC()); err != nil {
			log.Printf("label check: %v", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

type labelCandidate struct {
	Kind    string  `json:"kind"`
	Match   string  `json:"match"`
	Name    string  `json:"name,omitempty"`
	Minutes float64 `json:"minutes"`
}

func checkLabels(ctx context.Context, database *store.Postgres, command []string, now time.Time) error {
	config, _, err := store.PolicyInForce(ctx, database)
	if err != nil {
		return err
	}
	day := budget.AddDays(budget.DayOf(config, now), -1)
	reason := "Nightly label check for " + day
	changes, err := database.ListAgentChanges(ctx, 100)
	if err != nil {
		return err
	}
	for _, change := range changes {
		if change.Kind == store.AgentChangeLabels && strings.HasPrefix(change.Reason, reason) {
			return nil
		}
	}
	proposals, err := database.ListLabelProposals(ctx, "", 200)
	if err != nil {
		return err
	}
	answered := map[string]bool{}
	for _, proposal := range proposals {
		if strings.HasPrefix(proposal.Reason, reason) {
			return nil
		}
		if proposal.Status == "pending" || proposal.Status == "rejected" {
			for _, change := range proposal.Changes {
				answered[change.Kind+":"+strings.ToLower(change.Match)] = true
			}
		}
	}
	from, to := budget.DayStart(config, day), budget.DayEnd(config, day)
	records, _, err := database.ActivityRecords(ctx, from, to)
	if err != nil {
		return err
	}
	labels, err := database.ListActivityLabels(ctx)
	if err != nil {
		return err
	}
	summary := store.LabelsForSummary(labels)
	names, _ := database.AppNames(ctx)
	totals := map[string]*labelCandidate{}
	for _, segment := range activity.Build(records, from, to).Segments {
		if activity.LabelFor(summary, segment) != activity.Unlabeled {
			continue
		}
		kind, match := activity.LabelKindApp, segment.App
		if segment.Domain != "" {
			kind, match = activity.LabelKindSite, segment.Domain
		}
		if match == "" {
			continue
		}
		key := kind + ":" + strings.ToLower(match)
		if answered[key] {
			continue
		}
		if totals[key] == nil {
			totals[key] = &labelCandidate{Kind: kind, Match: match, Name: names[match]}
		}
		totals[key].Minutes += segment.End.Sub(segment.Start).Minutes()
	}
	candidates := []labelCandidate{}
	for _, candidate := range totals {
		if candidate.Minutes >= labelCheckMinutes {
			candidate.Minutes = math.Round(candidate.Minutes)
			candidates = append(candidates, *candidate)
		}
	}
	if len(candidates) == 0 {
		return nil
	}
	sort.Slice(candidates, func(i, j int) bool { return candidates[i].Minutes > candidates[j].Minutes })
	if len(candidates) > 60 {
		candidates = candidates[:60]
	}
	picked, err := askDistractions(ctx, command, candidates)
	if err != nil {
		return err
	}
	if len(picked) == 0 {
		return nil
	}
	_, err = database.CreateLabelProposal(ctx, picked, reason)
	return err
}

func labelPrompt(candidates []labelCandidate) string {
	encoded, _ := json.Marshal(candidates)
	return strings.Join([]string{
		"A person blocks distractions on their phone and computers. Below are apps and websites they used yesterday that have no label yet, with minutes.",
		"Pick the ones that are distractions: social feeds, video and streaming, games, shopping, memes, gossip, endless scrolling, adult content.",
		"Do NOT pick tools for work or study (editors, terminals, coding agents, docs, dictionaries, Anki, learning sites), communication (messengers, mail, calls), maps, banking, health, the system or launchers, or anything you are not sure about.",
		"Android apps are package names; name is what the phone shows.",
		"",
		"Items: " + string(encoded),
		"",
		"Do not use any tools. Answer with exactly one line of JSON and nothing else:",
		`{"distractions":[{"kind":"app|site","match":"exactly as given"}]}`,
	}, "\n")
}

func askDistractions(ctx context.Context, command []string, candidates []labelCandidate) ([]activity.LabelChange, error) {
	askCtx, cancel := context.WithTimeout(ctx, 5*time.Minute)
	defer cancel()
	arguments := append(append([]string{}, command[1:]...), labelPrompt(candidates))
	output, err := exec.CommandContext(askCtx, command[0], arguments...).Output()
	if err != nil {
		return nil, fmt.Errorf("label command: %w", err)
	}
	return parseDistractions(string(output), candidates), nil
}

// parseDistractions reads the answer and keeps only items that were asked
// about, so the judge can never label something else.
func parseDistractions(output string, candidates []labelCandidate) []activity.LabelChange {
	asked := map[string]labelCandidate{}
	for _, candidate := range candidates {
		asked[candidate.Kind+":"+strings.ToLower(candidate.Match)] = candidate
	}
	lines := strings.Split(strings.TrimSpace(output), "\n")
	for index := len(lines) - 1; index >= 0; index-- {
		line := strings.TrimSpace(lines[index])
		start, end := strings.Index(line, "{"), strings.LastIndex(line, "}")
		if start < 0 || end <= start {
			continue
		}
		var answer struct {
			Distractions []struct {
				Kind  string `json:"kind"`
				Match string `json:"match"`
			} `json:"distractions"`
		}
		if json.Unmarshal([]byte(line[start:end+1]), &answer) != nil {
			continue
		}
		changes := []activity.LabelChange{}
		for _, item := range answer.Distractions {
			candidate, ok := asked[item.Kind+":"+strings.ToLower(strings.TrimSpace(item.Match))]
			if !ok {
				continue
			}
			changes = append(changes, activity.LabelChange{Action: "set", Kind: candidate.Kind, Match: candidate.Match, Label: "distraction"})
		}
		return changes
	}
	return nil
}

// runReviews has the assistant review the day every evening, and the week
// and month at their ends (owner request 2026-11-29: "every day agent
// supposed to review the day and check what I actually did and didn't do").
func runReviews(ctx context.Context, server *httpapi.Server, command []string) {
	if len(command) == 0 {
		return
	}
	compose := func(ctx context.Context, prompt string) (string, error) {
		askCtx, cancel := context.WithTimeout(ctx, 5*time.Minute)
		defer cancel()
		output, err := exec.CommandContext(askCtx, command[0], append(append([]string{}, command[1:]...), prompt)...).Output()
		if err != nil {
			return "", fmt.Errorf("review command: %w", err)
		}
		return string(output), nil
	}
	ticker := time.NewTicker(10 * time.Minute)
	defer ticker.Stop()
	for {
		if err := server.WriteReviews(ctx, compose, time.Now().UTC()); err != nil {
			log.Printf("reviews: %v", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}
