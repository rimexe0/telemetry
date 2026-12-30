package httpapi

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestOnlyTheOwnerGetsTheMacsProfile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "enroll.mobileconfig")
	server, err := New(&fakeRepository{}, Config{IngestToken: "ingest", ReadToken: "read", MacProfile: path,
		OwnerAuthorized: func(r *http.Request) bool { return r.Header.Get("Authorization") == "Bearer owner" }})
	if err != nil {
		t.Fatal(err)
	}
	get := func(query, token string) *httptest.ResponseRecorder {
		request := httptest.NewRequest(http.MethodGet, "/v1/mac-profile"+query, nil)
		request.Header.Set("Authorization", "Bearer "+token)
		response := httptest.NewRecorder()
		server.ServeHTTP(response, request)
		return response
	}
	if r := get("?check=1", "owner"); r.Code != http.StatusOK || !strings.Contains(r.Body.String(), `"ready":false`) {
		t.Fatalf("before the setup: %d %s", r.Code, r.Body)
	}
	if r := get("", "owner"); r.Code != http.StatusNotFound || !strings.Contains(r.Body.String(), "te.rime.cyou/i/manage") {
		t.Fatalf("before the setup: %d %s", r.Code, r.Body)
	}
	if err := os.WriteFile(path, []byte("<plist>private identity</plist>"), 0o600); err != nil {
		t.Fatal(err)
	}
	for _, token := range []string{"", "read", "ingest"} {
		if r := get("", token); r.Code != http.StatusUnauthorized || strings.Contains(r.Body.String(), "private identity") {
			t.Fatalf("token %q: %d %s", token, r.Code, r.Body)
		}
	}
	r := get("", "owner")
	if r.Code != http.StatusOK || r.Body.String() != "<plist>private identity</plist>" || r.Header().Get("Content-Type") != "application/x-apple-aspen-config" ||
		r.Header().Get("Cache-Control") != "no-store" || !strings.Contains(r.Header().Get("Content-Disposition"), "Telemetry.mobileconfig") {
		t.Fatalf("%d %v", r.Code, r.Header())
	}
	if r := get("?check=1", "owner"); !strings.Contains(r.Body.String(), `"ready":true`) || strings.Contains(r.Body.String(), "private identity") {
		t.Fatalf("check: %s", r.Body)
	}
}
