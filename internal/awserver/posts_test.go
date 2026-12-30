package awserver

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestAPageAsksWhichPostsItMayShow(t *testing.T) {
	var host string
	var asked []string
	handler := Handler{ShowPosts: func(h string, ids []string) PostsShown {
		host, asked = h, ids
		return PostsShown{Limited: true, PerDay: 100, Left: 3, Shown: ids[:1]}
	}}
	call := func(body, origin string) *httptest.ResponseRecorder {
		request := httptest.NewRequest(http.MethodPost, "/api/telemetry/posts", strings.NewReader(body))
		if origin != "" {
			request.Header.Set("Origin", origin)
		}
		recorder := httptest.NewRecorder()
		handler.ServeHTTP(recorder, request)
		return recorder
	}
	recorder := call(`{"host":" X.com ","ids":["1","2"]}`, "chrome-extension://"+ExtensionID)
	if recorder.Code != http.StatusOK || host != "x.com" || len(asked) != 2 {
		t.Fatalf("%d %q %v", recorder.Code, host, asked)
	}
	// The names posts.js reads.
	var reply map[string]any
	if err := json.Unmarshal(recorder.Body.Bytes(), &reply); err != nil {
		t.Fatal(err)
	}
	if reply["limited"] != true || reply["per_day"] != 100.0 || reply["left"] != 3.0 || len(reply["shown"].([]any)) != 1 {
		t.Fatalf("got %s", recorder.Body)
	}
	host = ""
	// A web page cannot use up the owner's posts.
	if code := call(`{"host":"x.com","ids":["1"]}`, "https://x.com").Code; code != http.StatusForbidden || host != "" {
		t.Fatalf("a page's request = %d", code)
	}
	for _, bad := range []string{"nope", `{"host":"x.com","ids":["` + strings.Repeat(`1","`, maxPostIDs) + `1"]}`} {
		if code := call(bad, "").Code; code != http.StatusBadRequest || host != "" {
			t.Fatalf("bad body = %d", code)
		}
	}
}
