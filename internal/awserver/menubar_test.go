package awserver

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestTheMenuBarReadsTheCachedAnswerAndActsThroughTheCollector(t *testing.T) {
	fetched := time.Date(2026, 11, 29, 14, 0, 0, 0, time.UTC)
	calls := []string{}
	answered := []string{}
	server := httptest.NewServer(Handler{
		Now: func() ([]byte, time.Time) { return []byte(`{"timeline":[],"earn":{"enabled":true}}`), fetched },
		Earn: func(_ context.Context, method, path string, body []byte) (int, []byte) {
			calls = append(calls, method+" "+path+" "+string(body))
			return http.StatusCreated, []byte(`{"id":41}`)
		},
		Prompt: func() any { return map[string]any{"id": 7, "title": "Grayscale is off"} },
		AnswerPrompt: func(id int64, choice int) bool {
			answered = append(answered, strings.Repeat("x", int(id))+string(rune('0'+choice)))
			return id == 7
		},
		Backdate:   func() any { return nil },
		Extensions: func() any { return map[string]any{"folder": "/x/extension", "browsers": []any{}} },
	})
	defer server.Close()
	request := func(method, path, origin, body string) (int, string) {
		r, _ := http.NewRequest(method, server.URL+path, strings.NewReader(body))
		if origin != "" {
			r.Header.Set("Origin", origin)
		}
		response, err := http.DefaultClient.Do(r)
		if err != nil {
			t.Fatal(err)
		}
		defer response.Body.Close()
		reply, _ := io.ReadAll(response.Body)
		return response.StatusCode, string(reply)
	}
	if status, body := request(http.MethodGet, "/api/telemetry/now", "", ""); status != http.StatusOK ||
		!strings.Contains(body, `"fetched_at":"2026-11-29T14:00:00Z"`) || !strings.Contains(body, `"now":{"timeline":[],"earn":{"enabled":true}}`) {
		t.Fatalf("now %d: %s", status, body)
	}
	if status, body := request(http.MethodPost, "/api/telemetry/v1/earn/sessions", "", `{"kind":"work"}`); status != http.StatusCreated || body != `{"id":41}` {
		t.Fatalf("start %d: %s", status, body)
	}
	if status, _ := request(http.MethodGet, "/api/telemetry/v1/earn/sessions?from=a", "", ""); status != http.StatusCreated {
		t.Fatalf("list %d", status)
	}
	// A web page cannot start sessions or end a break.
	if status, _ := request(http.MethodPost, "/api/telemetry/v1/earn/break/urgent", "https://example.com", ""); status != http.StatusForbidden {
		t.Fatalf("web page got %d", status)
	}
	// Nor can an extension read or change the owner's routes.
	if status, _ := request(http.MethodGet, "/api/telemetry/v1/activity/summary", "chrome-extension://abc", ""); status != http.StatusForbidden {
		t.Fatalf("extension got %d", status)
	}
	if status, body := request(http.MethodGet, "/api/telemetry/extensions", "", ""); status != http.StatusOK || !strings.Contains(body, `"folder":"/x/extension"`) {
		t.Fatalf("extensions %d: %s", status, body)
	}
	if status, _ := request(http.MethodGet, "/api/telemetry/extensions", "moz-extension://abc", ""); status != http.StatusForbidden {
		t.Fatalf("extensions from an extension %d", status)
	}
	if strings.Join(calls, "|") != `POST earn/sessions {"kind":"work"}|GET earn/sessions?from=a ` {
		t.Fatalf("calls %q", calls)
	}
	if status, body := request(http.MethodGet, "/api/telemetry/prompt", "", ""); status != http.StatusOK || !strings.Contains(body, "Grayscale is off") {
		t.Fatalf("prompt %d: %s", status, body)
	}
	if status, _ := request(http.MethodPost, "/api/telemetry/prompt/7", "", `{"choice":1}`); status != http.StatusNoContent {
		t.Fatalf("answer %d", status)
	}
	if status, _ := request(http.MethodPost, "/api/telemetry/prompt/8", "", `{"choice":0}`); status != http.StatusNotFound {
		t.Fatalf("answer to a gone prompt %d", status)
	}
	if status, body := request(http.MethodGet, "/api/telemetry/backdate", "", ""); status != http.StatusOK || body != "{\"hint\":null}\n" {
		t.Fatalf("backdate %d: %q", status, body)
	}
}
