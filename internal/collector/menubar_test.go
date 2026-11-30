package collector

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/rimexe0/telemetry/internal/queue"
)

func TestTheMenuBarsCallsGoToTheServerAsThisComputer(t *testing.T) {
	var mu sync.Mutex
	seen := []string{}
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.Header.Get("Authorization") != "Bearer s" || request.Header.Get("X-Telemetry-Device-ID") != "mac" {
			writer.WriteHeader(http.StatusUnauthorized)
			return
		}
		body, _ := io.ReadAll(request.Body)
		mu.Lock()
		seen = append(seen, request.Method+" "+request.URL.RequestURI()+" "+string(body))
		mu.Unlock()
		if request.URL.Path == "/v1/device/now" {
			writer.Write([]byte(`{"timeline":[],"fingerprint":"f2","earn":{"enabled":true}}`))
			return
		}
		writer.Write([]byte(`{"ok":true}`))
	}))
	defer server.Close()
	q, _ := queue.Open(filepath.Join(t.TempDir(), "q.sqlite3"))
	defer q.Close()
	host := Host{Queue: q, DeviceID: "mac"}
	blocker := &Blocker{Credentials: &Credentials{BaseURL: server.URL, DeviceID: "mac", Secret: "s"}, HTTP: server.Client(), host: &host}
	ctx := context.Background()

	if status, _ := blocker.EarnCall(ctx, http.MethodPost, "earn/sessions", []byte(`{"kind":"work","task_id":3}`)); status != http.StatusOK {
		t.Fatalf("start = %d", status)
	}
	// A change fetches the new answer, which the app then reads.
	if raw, fetched := blocker.Now(); !strings.Contains(string(raw), `"earn":{"enabled":true}`) || fetched.IsZero() {
		t.Fatalf("now after a change = %s at %v", raw, fetched)
	}
	if status, _ := blocker.EarnCall(ctx, http.MethodGet, "earn/sessions?from=2026-11-29&to=2026-11-30", nil); status != http.StatusOK {
		t.Fatalf("list = %d", status)
	}
	if status, _ := blocker.EarnCall(ctx, http.MethodPut, "earn/plan/2026-11-30", []byte(`{"confirm":true}`)); status != http.StatusOK {
		t.Fatalf("plan = %d", status)
	}
	for _, call := range []struct{ method, path string }{
		{http.MethodPost, "earn/today"}, {http.MethodGet, "earn/break/urgent"}, {http.MethodPost, "device/door"},
		{http.MethodPost, "earn/sessions/../../policy/config"}, {http.MethodDelete, "earn/sessions/4"}, {http.MethodPut, "earn/plan/tomorrow"},
	} {
		if status, _ := blocker.EarnCall(ctx, call.method, call.path, nil); status != http.StatusNotFound {
			t.Fatalf("%s %s = %d, want refused", call.method, call.path, status)
		}
	}
	if status, _ := blocker.EarnCall(ctx, http.MethodPost, "earn/sessions/4/answer", []byte(`not json`)); status != http.StatusBadRequest {
		t.Fatalf("bad body = %d", status)
	}
	mu.Lock()
	defer mu.Unlock()
	want := []string{
		// With earning on, the learned targets are read once, not at every refresh.
		`POST /v1/earn/sessions {"kind":"work","task_id":3}`, "GET /v1/device/now ", "GET /v1/tasks ",
		"GET /v1/earn/sessions?from=2026-11-29&to=2026-11-30 ", `PUT /v1/earn/plan/2026-11-30 {"confirm":true}`, "GET /v1/device/now ",
	}
	if strings.Join(seen, "\n") != strings.Join(want, "\n") {
		t.Fatalf("server saw:\n%s", strings.Join(seen, "\n"))
	}
}

func TestBackdateOffersTheWorkBeforeTheStart(t *testing.T) {
	start := time.Date(2026, 11, 29, 14, 20, 0, 0, time.UTC)
	blocker := &Blocker{}
	// Mail until 14:04, then Anki and its site until the start at 14:20.
	for at := start.Add(-30 * time.Minute); at.Before(start); at = at.Add(10 * time.Second) {
		name := "Mail"
		if !at.Before(start.Add(-16 * time.Minute)) {
			name = "Anki"
			if at.Minute()%3 == 0 {
				name = "www.ankiweb.net"
			}
		}
		blocker.seen.add(at, name)
	}
	blocker.raw = []byte(`{"earn":{"tasks":[{"id":3,"title":"Japanese","targets":["Anki","ankiweb.net"]}],
		"session":{"id":41,"kind":"work","task_id":3,"phase":"work","started_at":"2026-11-29T14:20:00Z"}}}`)
	hint := blocker.Backdate(start.Add(time.Minute))
	if hint == nil || hint.SessionID != 41 || hint.Task != "Japanese" || !hint.Since.Equal(start.Add(-16*time.Minute)) {
		t.Fatalf("hint = %+v", hint)
	}
	// Targets learned on the server, and never into the previous break.
	blocker.targets.byTask = map[int64][]string{3: {"Anki"}}
	blocker.raw = []byte(`{"timeline":[{"from":"2026-11-29T14:00:00Z","to":"2026-11-29T14:08:00Z","decision":{"mode":"break","rest":true}},
		{"from":"2026-11-29T14:08:00Z","to":"2026-11-29T15:00:00Z","decision":{"mode":"work"}}],
		"earn":{"tasks":[{"id":3,"title":"Japanese"}],"session":{"id":41,"kind":"work","task_id":3,"started_at":"2026-11-29T14:20:00Z"}}}`)
	if hint := blocker.Backdate(start); hint == nil || !hint.Since.Equal(start.Add(-12*time.Minute)) {
		t.Fatalf("hint after the break = %+v", hint)
	}
	blocker.targets.byTask = nil
	// Never before the previous break's end.
	blocker.raw = []byte(`{"earn":{"tasks":[{"id":3,"title":"Japanese","targets":["Anki"]}],
		"session":{"id":41,"kind":"work","task_id":3,"started_at":"2026-11-29T14:20:00Z","not_before":"2026-11-29T14:10:00Z"}}}`)
	if hint := blocker.Backdate(start); hint == nil || !hint.Since.Equal(start.Add(-10*time.Minute)) {
		t.Fatalf("hint after a break = %+v", hint)
	}
	// Nothing to offer: no targets learned, a window session, already moved.
	for _, raw := range []string{
		`{"earn":{"tasks":[{"id":3,"title":"Japanese"}],"session":{"id":41,"kind":"work","task_id":3,"started_at":"2026-11-29T14:20:00Z"}}}`,
		`{"earn":{"tasks":[{"id":3,"targets":["Anki"]}],"session":{"id":41,"kind":"window","started_at":"2026-11-29T14:20:00Z"}}}`,
		`{"earn":{"tasks":[{"id":3,"targets":["Anki"]}],"session":{"id":41,"kind":"work","task_id":3,"backdated_from":"2026-11-29T14:21:00Z","started_at":"2026-11-29T14:20:00Z"}}}`,
		`{"earn":{"enabled":false}}`, `{}`,
	} {
		blocker.raw = []byte(raw)
		if hint := blocker.Backdate(start); hint != nil {
			t.Fatalf("%s offered %+v", raw, hint)
		}
	}
}

func TestBackdateNeedsWorkUpToTheStart(t *testing.T) {
	start := time.Date(2026, 11, 29, 14, 20, 0, 0, time.UTC)
	entries := []seenEntry{}
	for at := start.Add(-20 * time.Minute); at.Before(start.Add(-5 * time.Minute)); at = at.Add(time.Second) {
		entries = append(entries, seenEntry{at, "Anki"})
	}
	for at := start.Add(-5 * time.Minute); at.Before(start); at = at.Add(time.Second) {
		entries = append(entries, seenEntry{at, "Mail"})
	}
	if since := earliestStretch(entries, []string{"anki"}, start.Add(-time.Hour), start); !since.IsZero() {
		t.Fatalf("work that stopped five minutes before the start was offered from %v", since)
	}
}

func TestOwnerRoutesGoWithThePanelSessionTradedForThisComputer(t *testing.T) {
	var mu sync.Mutex
	seen := []string{}
	trades := 0
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		mu.Lock()
		defer mu.Unlock()
		if request.URL.Path == "/v1/device/panel-session" {
			if request.Header.Get("Authorization") != "Bearer s" {
				writer.WriteHeader(http.StatusUnauthorized)
				return
			}
			trades++
			writer.Write([]byte(`{"cookie":"telemetry_device_session=c` + string(rune('0'+trades)) + `","expires_at":"` + time.Now().Add(24*time.Hour).Format(time.RFC3339) + `"}`))
			return
		}
		if request.URL.Path == "/v1/device/now" {
			writer.Write([]byte(`{"timeline":[]}`))
			return
		}
		cookie := request.Header.Get("Cookie")
		seen = append(seen, request.Method+" "+request.URL.RequestURI()+" "+cookie)
		// The first session stops being taken after the first call.
		if cookie == "telemetry_device_session=c1" && len(seen) > 1 {
			writer.WriteHeader(http.StatusUnauthorized)
			return
		}
		if cookie == "" || request.Header.Get("Authorization") != "" {
			writer.WriteHeader(http.StatusUnauthorized)
			return
		}
		writer.Write([]byte(`{"ok":true}`))
	}))
	defer server.Close()
	q, _ := queue.Open(filepath.Join(t.TempDir(), "q.sqlite3"))
	defer q.Close()
	host := Host{Queue: q, DeviceID: "mac"}
	blocker := &Blocker{Credentials: &Credentials{BaseURL: server.URL, DeviceID: "mac", Secret: "s"}, HTTP: server.Client(), host: &host}
	ctx := context.Background()

	for _, call := range []struct{ method, path string }{
		{http.MethodGet, "activity/summary?date=2026-11-30"},
		{http.MethodPut, "policy/config"},
		{http.MethodPost, "habits/4/tick"},
	} {
		if status, _ := blocker.EarnCall(ctx, call.method, call.path, []byte(`{}`)); status != http.StatusOK {
			t.Fatalf("%s %s = %d", call.method, call.path, status)
		}
	}
	for _, call := range []struct{ method, path string }{
		{http.MethodDelete, "habits/4"}, {http.MethodPost, "policy/config"}, {http.MethodGet, "pairing/sessions"},
		{http.MethodPost, "devices/mac/revoke"}, {http.MethodGet, "observations"}, {http.MethodPut, "lock/pin"},
	} {
		if status, _ := blocker.EarnCall(ctx, call.method, call.path, nil); status != http.StatusNotFound {
			t.Fatalf("%s %s = %d, want refused", call.method, call.path, status)
		}
	}
	mu.Lock()
	defer mu.Unlock()
	want := []string{
		"GET /v1/activity/summary?date=2026-11-30 telemetry_device_session=c1",
		// Refused: traded once more and sent again.
		"PUT /v1/policy/config telemetry_device_session=c1",
		"PUT /v1/policy/config telemetry_device_session=c2",
		"POST /v1/habits/4/tick telemetry_device_session=c2",
	}
	if strings.Join(seen, "\n") != strings.Join(want, "\n") || trades != 2 {
		t.Fatalf("trades %d, server saw:\n%s", trades, strings.Join(seen, "\n"))
	}
}
