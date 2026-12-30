package httpapi

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestTheMacsProfileIsTakenOnceByTheOwnerThemselves(t *testing.T) {
	path := filepath.Join(t.TempDir(), "enroll.mobileconfig")
	devices := NewDeviceSessions([]byte("0123456789abcdef0123456789abcdef"), time.Hour)
	server, err := New(&fakeRepository{}, Config{IngestToken: "ingest", ReadToken: "read", MacProfile: path, DeviceSessions: devices,
		OwnerAuthorized: func(r *http.Request) bool { return r.Header.Get("Authorization") == "Bearer owner" }})
	if err != nil {
		t.Fatal(err)
	}
	call := func(method, body, token string, cookie *http.Cookie) *httptest.ResponseRecorder {
		request := httptest.NewRequest(method, "/v1/mac-profile", strings.NewReader(body))
		request.Header.Set("Authorization", "Bearer "+token)
		if cookie != nil {
			request.AddCookie(cookie)
		}
		response := httptest.NewRecorder()
		server.ServeHTTP(response, request)
		return response
	}
	const yes, secret = `{"understood":true}`, "<plist>private identity</plist>"
	make := func(age time.Duration) {
		if err := os.WriteFile(path, []byte(secret), 0o600); err != nil {
			t.Fatal(err)
		}
		at := time.Now().Add(-age)
		os.Chtimes(path, at, at)
	}
	if r := call("GET", "", "owner", nil); !strings.Contains(r.Body.String(), `"ready":false`) {
		t.Fatalf("before the setup: %s", r.Body)
	}
	make(0)
	// A paired device's session is the owner's elsewhere, but not here.
	value, _ := devices.issue("android-1")
	session := &http.Cookie{Name: deviceSessionCookieName, Value: value}
	lock := httptest.NewRequest("GET", "/v1/lock", nil)
	lock.AddCookie(session)
	if !server.ownerAuthorized(lock) {
		t.Fatal("the device session in this test is not a working one")
	}
	for name, r := range map[string]*httptest.ResponseRecorder{
		"nobody": call("POST", yes, "", nil), "read token": call("POST", yes, "read", nil), "device": call("POST", yes, "", session), "device asking": call("GET", "", "", session),
	} {
		if r.Code != http.StatusUnauthorized || strings.Contains(r.Body.String(), "private") {
			t.Errorf("%s: %d %s", name, r.Code, r.Body)
		}
	}
	for _, body := range []string{"", "{}", `{"understood":false}`} {
		if r := call("POST", body, "owner", nil); r.Code != http.StatusBadRequest || strings.Contains(r.Body.String(), "private") {
			t.Errorf("without saying so (%q): %d %s", body, r.Code, r.Body)
		}
	}
	if r := call("GET", "", "owner", nil); !strings.Contains(r.Body.String(), `"ready":true`) || !strings.Contains(r.Body.String(), "expires_at") {
		t.Fatalf("waiting: %s", r.Body)
	}
	r := call("POST", yes, "owner", nil)
	if r.Code != http.StatusOK || r.Body.String() != secret || r.Header().Get("Cache-Control") != "no-store" || !strings.Contains(r.Header().Get("Content-Disposition"), "Telemetry.mobileconfig") {
		t.Fatalf("%d %v %s", r.Code, r.Header(), r.Body)
	}
	if left, _ := filepath.Glob(path + "*"); len(left) != 0 {
		t.Errorf("still on the server: %v", left)
	}
	if r := call("POST", yes, "owner", nil); r.Code != http.StatusNotFound {
		t.Errorf("a second time: %d", r.Code)
	}
	make(macProfileLife + time.Minute)
	if r := call("POST", yes, "owner", nil); r.Code != http.StatusNotFound || strings.Contains(r.Body.String(), "private") {
		t.Errorf("an old one: %d %s", r.Code, r.Body)
	}
	if _, err := os.Stat(path); !os.IsNotExist(err) {
		t.Error("an old profile stays on the server")
	}
}
