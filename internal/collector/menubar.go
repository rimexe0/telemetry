package collector

import (
	"bytes"
	"context"
	"encoding/json"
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

// earnPaths are the server calls the menu bar app may make, by method.
var earnPaths = map[string]*regexp.Regexp{
	http.MethodGet:  regexp.MustCompile(`^earn/(today|day/\d{4}-\d{2}-\d{2}|plan/\d{4}-\d{2}-\d{2}|sessions)$`),
	http.MethodPost: regexp.MustCompile(`^(earn/(sessions|sessions/\d+/(stop|answer|backdate)|break/urgent|recovery)|tasks/\d+/(done|undone))$`),
	http.MethodPut:  regexp.MustCompile(`^earn/plan/\d{4}-\d{2}-\d{2}$`),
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
	pattern := earnPaths[method]
	if pattern == nil || !pattern.MatchString(route) {
		return http.StatusNotFound, errorBody("not_found", "Not a call the menu bar can make.")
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
	status, reply, err := b.deviceRequest(ctx, method, "/v1/"+route, body)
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

// earnNow is the part of the earn state the hint reads.
type earnNow struct {
	Earn *struct {
		Tasks []struct {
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
			Backdated bool       `json:"backdated"`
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
	if session.Kind != "work" || session.Backdated || session.StartedAt.IsZero() {
		return nil
	}
	var title string
	var targets []string
	for _, task := range state.Earn.Tasks {
		if task.ID == session.TaskID {
			title, targets = task.Title, task.Targets
		}
	}
	floor := session.StartedAt.Add(-backdateMost)
	if session.NotBefore != nil && session.NotBefore.After(floor) {
		floor = *session.NotBefore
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
