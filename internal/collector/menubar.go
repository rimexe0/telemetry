package collector

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"time"
)

// The menu bar app inside the same bundle (mac/) shows tasks, sessions,
// breaks and notices. It never holds the device credentials: it reads the
// cached /v1/device/now answer here, so it keeps following the timeline
// offline, and makes its earn calls through the collector.

// earnPaths are the server calls the menu bar app may make with this
// computer's device credential, by method: tasks, sessions, plans, goals
// and the device's habit routes.
var earnPaths = map[string]*regexp.Regexp{
	http.MethodGet:   regexp.MustCompile(`^(earn/(today|day/\d{4}-\d{2}-\d{2}|plan/\d{4}-\d{2}-\d{2}|sessions)|goals|tasks|device/day|device/habits/heatmap)$`),
	http.MethodPost:  regexp.MustCompile(`^(earn/(sessions|sessions/\d+/(stop|answer|backdate)|break/urgent|recovery)|tasks/\d+/(done|undone)|goals|tasks)$`),
	http.MethodPatch: regexp.MustCompile(`^(goals|tasks)/\d+$`),
	http.MethodPut:   regexp.MustCompile(`^earn/plan/\d{4}-\d{2}-\d{2}$`),
}

// ownerPaths are the owner's routes the app's main window reads and
// changes, as the phone does: with the panel session this computer trades
// its device credential for (POST /v1/device/panel-session). A fixed list.
var ownerPaths = map[string]*regexp.Regexp{
	http.MethodGet:    regexp.MustCompile(`^(activity/(summary|days)|policy/config|lock|activity-labels|habits|devices)$`),
	http.MethodPost:   regexp.MustCompile(`^(habits|habits/\d+/(tick|untick)|activity-label-proposals/\d+/(accept|reject))$`),
	http.MethodPatch:  regexp.MustCompile(`^habits/\d+$`),
	http.MethodPut:    regexp.MustCompile(`^(policy/config|lock)$`),
	http.MethodDelete: regexp.MustCompile(`^activity-labels/\d+$`),
}

// Now returns the last /v1/device/now answer as the server sent it, cached
// across restarts, and when it was fetched (zero when it came from the
// cache at start).
func (b *Blocker) Now() ([]byte, time.Time) {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.raw, b.fetchedAt
}

// EarnCall makes one of the menu bar app's calls to the server as this
// device: path is the part after /v1/, such as "earn/sessions" or
// "tasks/3/done", with an optional query for GET. A call that changed
// something fetches the new answer first, so the app reads the new state at
// once.
func (b *Blocker) EarnCall(ctx context.Context, method, path string, body []byte) (int, []byte) {
	route, query, _ := strings.Cut(path, "?")
	owner := false
	if pattern := earnPaths[method]; pattern == nil || !pattern.MatchString(route) {
		if pattern := ownerPaths[method]; pattern == nil || !pattern.MatchString(route) {
			return http.StatusNotFound, errorBody("not_found", "Not a call the menu bar can make.")
		}
		owner = true
	}
	if b.Credentials == nil {
		return http.StatusServiceUnavailable, errorBody("not_paired", "This computer is not connected to Telemetry.")
	}
	if method == http.MethodGet {
		body = nil
		if query != "" {
			route += "?" + query
		}
	} else {
		if len(bytes.TrimSpace(body)) == 0 {
			body = []byte("{}")
		}
		if !json.Valid(body) {
			return http.StatusBadRequest, errorBody("invalid_body", "The request body must be JSON.")
		}
	}
	request := b.deviceRequest
	if owner {
		request = b.ownerRequest
	}
	status, reply, err := request(ctx, method, "/v1/"+route, body)
	var refused sessionRefused
	if errors.As(err, &refused) {
		// Reached, but the server gave this computer no session: not worth
		// sending again.
		return http.StatusForbidden, errorBody("no_session", "The server doesn't let this computer change your settings.")
	}
	if err != nil {
		return http.StatusBadGateway, errorBody("unreachable", "The Telemetry server can't be reached right now, so this can't be done.")
	}
	if method != http.MethodGet && status >= 200 && status < 300 {
		b.mu.Lock()
		host := b.host
		b.mu.Unlock()
		if host != nil {
			b.refresh(ctx, *host)
		}
	}
	return status, reply
}

// ownerSession is the panel session traded for this computer's device
// credential, kept in memory and traded again an hour before it ends or
// when the server stops taking it.
type ownerSession struct {
	cookie string
	until  time.Time
}

// sessionRefused is a server that answered the trade without a session.
type sessionRefused struct{ status int }

func (e sessionRefused) Error() string {
	return fmt.Sprintf("the server gave no session (%d)", e.status)
}

// ownerRequest makes one request to an owner route with the panel session,
// trading for one first when there is none. A 401 trades once more.
func (b *Blocker) ownerRequest(ctx context.Context, method, path string, body []byte) (int, []byte, error) {
	for attempt := 0; ; attempt++ {
		cookie, err := b.ownerCookie(ctx)
		if err != nil {
			return 0, nil, err
		}
		status, reply, err := b.send(ctx, method, path, body, map[string]string{"Cookie": cookie})
		if err != nil || status != http.StatusUnauthorized || attempt > 0 {
			return status, reply, err
		}
		b.mu.Lock()
		if b.owner.cookie == cookie {
			b.owner = ownerSession{}
		}
		b.mu.Unlock()
	}
}

func (b *Blocker) ownerCookie(ctx context.Context) (string, error) {
	b.mu.Lock()
	kept := b.owner
	b.mu.Unlock()
	if kept.cookie != "" && time.Now().Before(kept.until.Add(-time.Hour)) {
		return kept.cookie, nil
	}
	status, reply, err := b.deviceRequest(ctx, http.MethodPost, "/v1/device/panel-session", []byte("{}"))
	if err != nil {
		return "", err
	}
	var traded struct {
		Cookie    string    `json:"cookie"`
		ExpiresAt time.Time `json:"expires_at"`
	}
	if status != http.StatusOK || json.Unmarshal(reply, &traded) != nil || traded.Cookie == "" {
		if kept.cookie != "" && time.Now().Before(kept.until) {
			return kept.cookie, nil
		}
		return "", sessionRefused{status}
	}
	if traded.ExpiresAt.IsZero() {
		traded.ExpiresAt = time.Now().Add(2 * time.Hour)
	}
	b.mu.Lock()
	b.owner = ownerSession{cookie: traded.Cookie, until: traded.ExpiresAt}
	b.mu.Unlock()
	return traded.Cookie, nil
}

// seenSpan is how far back the collector keeps what was in front, for
// offering an earlier start of a session that was started late.
const (
	seenSpan = 70 * time.Minute
	// backdateMost is the furthest the server moves a start back.
	backdateMost = 60 * time.Minute
	// seenGap is the longest pause in work that still counts as one stretch.
	seenGap = 2 * time.Minute
	// backdateLeast is the least earlier work worth offering.
	backdateLeast = 3 * time.Minute
)

// seenLog keeps one entry per second of what was in front: the app, and the
// site last asked about by the browser extension.
type seenLog struct {
	mu      sync.Mutex
	entries []seenEntry
}

type seenEntry struct {
	at   time.Time
	name string
}

func (s *seenLog) add(at time.Time, name string) {
	name = strings.TrimSpace(name)
	if name == "" {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.entries = append(s.entries, seenEntry{at, name})
	cut := 0
	for cut < len(s.entries) && at.Sub(s.entries[cut].at) > seenSpan {
		cut++
	}
	s.entries = s.entries[cut:]
}

func (s *seenLog) snapshot() []seenEntry {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]seenEntry{}, s.entries...)
}

// BackdateHint is an earlier start the menu bar app may offer.
type BackdateHint struct {
	SessionID int64     `json:"session_id"`
	TaskID    int64     `json:"task_id"`
	Task      string    `json:"task"`
	Since     time.Time `json:"since"`
}

// earnNow is the part of the answer the hint reads.
type earnNow struct {
	Timeline []struct {
		From     time.Time `json:"from"`
		To       time.Time `json:"to"`
		Decision struct {
			Rest bool `json:"rest"`
		} `json:"decision"`
	} `json:"timeline"`
	Earn *struct {
		Enabled bool `json:"enabled"`
		Tasks   []struct {
			ID      int64    `json:"id"`
			Title   string   `json:"title"`
			Targets []string `json:"targets"`
		} `json:"tasks"`
		Session *struct {
			ID        int64      `json:"id"`
			Kind      string     `json:"kind"`
			TaskID    int64      `json:"task_id"`
			Phase     string     `json:"phase"`
			StartedAt time.Time  `json:"started_at"`
			NotBefore *time.Time `json:"not_before"`
			// BackdatedFrom is set once the start was moved.
			BackdatedFrom *time.Time `json:"backdated_from"`
		} `json:"session"`
	} `json:"earn"`
}

// Backdate looks for work on the running session's task in what was in
// front before the session started: one stretch of the task's learned
// targets reaching up to the start. It returns nil when there is nothing
// worth offering.
func (b *Blocker) Backdate(now time.Time) *BackdateHint {
	raw, _ := b.Now()
	var state earnNow
	if json.Unmarshal(raw, &state) != nil || state.Earn == nil || state.Earn.Session == nil {
		return nil
	}
	session := state.Earn.Session
	if session.Kind != "work" || session.BackdatedFrom != nil || session.StartedAt.IsZero() {
		return nil
	}
	var title string
	var targets []string
	for _, task := range state.Earn.Tasks {
		if task.ID == session.TaskID {
			title, targets = task.Title, task.Targets
		}
	}
	if len(targets) == 0 {
		targets = b.targets.of(session.TaskID)
	}
	floor := session.StartedAt.Add(-backdateMost)
	if session.NotBefore != nil && session.NotBefore.After(floor) {
		floor = *session.NotBefore
	}
	// Never into the previous break: the server refuses that.
	for _, segment := range state.Timeline {
		if segment.Decision.Rest && !segment.To.After(session.StartedAt) && segment.To.After(floor) {
			floor = segment.To
		}
	}
	since := earliestStretch(b.seen.snapshot(), targets, floor, session.StartedAt)
	if since.IsZero() || session.StartedAt.Sub(since) < backdateLeast {
		return nil
	}
	return &BackdateHint{SessionID: session.ID, TaskID: session.TaskID, Task: title, Since: since.Truncate(time.Minute)}
}

// earliestStretch is the start of the stretch of target entries that runs,
// with pauses no longer than seenGap, up to start; zero when there is none.
func earliestStretch(entries []seenEntry, targets []string, floor, start time.Time) time.Time {
	if len(targets) == 0 {
		return time.Time{}
	}
	matches := func(name string) bool {
		name = strings.ToLower(name)
		for _, target := range targets {
			target = strings.ToLower(strings.TrimSpace(target))
			if target != "" && (name == target || strings.HasSuffix(name, "."+target)) {
				return true
			}
		}
		return false
	}
	since, last := time.Time{}, start
	for index := len(entries) - 1; index >= 0; index-- {
		entry := entries[index]
		if !entry.at.Before(start) {
			continue
		}
		if entry.at.Before(floor) || last.Sub(entry.at) > seenGap {
			break
		}
		if matches(entry.name) {
			since, last = entry.at, entry.at
		}
	}
	return since
}

// taskTargets are the apps and sites each task learned from "yes" answers,
// read from the server's task list now and then.
type taskTargets struct {
	mu      sync.Mutex
	byTask  map[int64][]string
	fetched time.Time
}

// targetsEvery is how often the learned targets are read again.
const targetsEvery = 10 * time.Minute

func (t *taskTargets) of(task int64) []string {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.byTask[task]
}

// refreshTargets reads the task list's targets when earning is on and the
// copy is old.
func (b *Blocker) refreshTargets(ctx context.Context, now time.Time) {
	raw, _ := b.Now()
	var state earnNow
	if json.Unmarshal(raw, &state) != nil || state.Earn == nil || !state.Earn.Enabled {
		return
	}
	b.targets.mu.Lock()
	due := now.Sub(b.targets.fetched) >= targetsEvery
	b.targets.mu.Unlock()
	if !due {
		return
	}
	status, reply, err := b.deviceRequest(ctx, http.MethodGet, "/v1/tasks", nil)
	if err != nil || status != http.StatusOK {
		return
	}
	var list struct {
		Targets []struct {
			TaskID int64  `json:"task_id"`
			Value  string `json:"value"`
		} `json:"targets"`
	}
	if json.Unmarshal(reply, &list) != nil {
		return
	}
	byTask := map[int64][]string{}
	for _, target := range list.Targets {
		byTask[target.TaskID] = append(byTask[target.TaskID], target.Value)
	}
	b.targets.mu.Lock()
	b.targets.byTask, b.targets.fetched = byTask, now
	b.targets.mu.Unlock()
}
