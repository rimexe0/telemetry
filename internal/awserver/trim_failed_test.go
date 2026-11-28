package awserver

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestTrimFailedIsPassedOn(t *testing.T) {
	var got []string
	handler := Handler{TrimFailed: func(host, address, what string) { got = append(got, host, address, what) }}
	recorder := httptest.NewRecorder()
	body := `{"host":"WWW.YouTube.com","url":"https://www.youtube.com/watch?v=a","what":"showing ytd-compact-video-renderer"}`
	handler.ServeHTTP(recorder, httptest.NewRequest(http.MethodPost, "/api/telemetry/trim-failed", strings.NewReader(body)))
	if recorder.Code != http.StatusNoContent || len(got) != 3 || got[0] != "www.youtube.com" || got[2] != "showing ytd-compact-video-renderer" {
		t.Fatalf("%d %v", recorder.Code, got)
	}
	bad := httptest.NewRecorder()
	handler.ServeHTTP(bad, httptest.NewRequest(http.MethodPost, "/api/telemetry/trim-failed", strings.NewReader("nope")))
	if bad.Code != http.StatusBadRequest || len(got) != 3 {
		t.Fatalf("bad body = %d", bad.Code)
	}
	// A web page's request carries its origin and is refused.
	page := httptest.NewRequest(http.MethodPost, "/api/telemetry/trim-failed", strings.NewReader(body))
	page.Header.Set("Origin", "https://www.youtube.com")
	refused := httptest.NewRecorder()
	handler.ServeHTTP(refused, page)
	if len(got) != 3 {
		t.Fatalf("a page's report was taken: %d", refused.Code)
	}
}
