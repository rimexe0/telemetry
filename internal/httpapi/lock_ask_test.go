package httpapi

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestOnlyTheOwnerAsksTheLockToOpen(t *testing.T) {
	repository := &fakeRepository{}
	server, err := New(repository, Config{IngestToken: "ingest", ReadToken: "read",
		OwnerAuthorized: func(r *http.Request) bool { return r.Header.Get("Authorization") == "Bearer owner" }})
	if err != nil {
		t.Fatal(err)
	}
	ask := func(token string) *httptest.ResponseRecorder {
		request := httptest.NewRequest(http.MethodPost, "/v1/lock/ask", nil)
		request.Header.Set("Authorization", "Bearer "+token)
		response := httptest.NewRecorder()
		server.ServeHTTP(response, request)
		return response
	}
	if r := ask("owner"); r.Code != http.StatusLocked {
		t.Fatalf("with nothing locked: %d %s", r.Code, r.Body)
	}
	repository.lockState.Locked = true
	if r := ask("read"); r.Code != http.StatusUnauthorized || repository.lockState.OpensAt != nil {
		t.Fatalf("an agent's token: %d %s", r.Code, r.Body)
	}
	if r := ask("owner"); r.Code != http.StatusOK || !strings.Contains(r.Body.String(), "opens_at") {
		t.Fatalf("the owner: %d %s", r.Code, r.Body)
	}
}
