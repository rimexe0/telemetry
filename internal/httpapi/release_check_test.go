package httpapi

import (
	"net/http"
	"testing"
)

func TestReleaseCheckNeedsADeviceOrTheOwner(t *testing.T) {
	calls := 0
	open, err := New(&fakeRepository{}, Config{IngestToken: "i", ReadToken: "r", OwnerAuthorized: func(*http.Request) bool { return true }, ReleaseCheck: func() { calls++ }})
	if err != nil {
		t.Fatal(err)
	}
	if response, _ := serve(t, open, http.MethodPost, "/v1/device/release-check", ""); response.Code != http.StatusAccepted || calls != 1 {
		t.Fatalf("release check = %d, calls %d", response.Code, calls)
	}
	closed, err := New(&fakeRepository{}, Config{IngestToken: "i", ReadToken: "r", OwnerAuthorized: func(*http.Request) bool { return false }, ReleaseCheck: func() { calls++ }})
	if err != nil {
		t.Fatal(err)
	}
	if response, _ := serve(t, closed, http.MethodPost, "/v1/device/release-check", ""); response.Code != http.StatusUnauthorized || calls != 1 {
		t.Fatalf("without a credential = %d, calls %d", response.Code, calls)
	}
	if response, _ := serve(t, ownerTestServer(t, &fakeRepository{}), http.MethodPost, "/v1/device/release-check", ""); response.Code != http.StatusNotImplemented {
		t.Fatalf("without an updater = %d", response.Code)
	}
}
