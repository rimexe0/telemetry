package httpapi

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/rimexe0/telemetry/internal/enrollment"
	"github.com/rimexe0/telemetry/internal/policy"
	"github.com/rimexe0/telemetry/internal/store"
)

// postsRepository keeps each source's records apart and the change asked for.
type postsRepository struct {
	*fakeRepository
	bySource map[string][]store.ObservationView
	queried  []string
	change   store.ScheduleChange
}

func (r *postsRepository) QueryObservations(_ context.Context, query store.Query) ([]store.ObservationView, error) {
	r.queried = append(r.queried, query.SourceInstanceKey)
	return r.bySource[query.SourceInstanceKey], nil
}

func (r *postsRepository) ApplyBlockingSchedule(_ context.Context, change store.ScheduleChange, _ string) (store.AgentChange, policy.Config, error) {
	r.change = change
	return store.AgentChange{}, policy.Config{}, nil
}

func postsServer(t *testing.T, config policy.Config, bySource map[string][]store.ObservationView) (*Server, *postsRepository) {
	t.Helper()
	repository := &postsRepository{fakeRepository: &fakeRepository{policies: []store.PolicyVersion{{ID: 1, Config: config}}}, bySource: bySource}
	revoked := time.Now()
	server, err := New(repository, Config{
		IngestToken: "ingest-secret", ReadToken: "read-secret",
		DeviceAuthorized: func(_ context.Context, id, token string) (bool, bool, error) {
			return true, token == "device-secret", nil
		},
		OwnerAuthorized: func(r *http.Request) bool { return r.Header.Get("Authorization") == "Bearer owner" },
		ListDevices: func(context.Context) ([]enrollment.Device, error) {
			return []enrollment.Device{{DeviceID: "mac"}, {DeviceID: "catchy"}, {DeviceID: "android-1"}, {DeviceID: "old", RevokedAt: &revoked}}, nil
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	return server, repository
}

func seenRecord(day string, posts int) []store.ObservationView {
	payload, _ := json.Marshal(map[string]any{"day": day, "posts": posts})
	return []store.ObservationView{{Kind: "desktop.posts_seen", OriginalPayload: payload}}
}

func TestComputersHearWhatTheOthersShowed(t *testing.T) {
	config := policy.Config{Timezone: "Europe/Istanbul", Blocking: true, ClosedByDefault: true, PostLimit: policy.PostLimit{PerDay: 100}}
	day := policy.Evaluate(config, 1, policy.Facts{}, time.Now()).Posts.Day
	server, _ := postsServer(t, config, map[string][]store.ObservationView{
		"telemetry-desktop:mac:posts": seenRecord(day, 30), "telemetry-desktop:catchy:posts": seenRecord(day, 12), "telemetry-desktop:old:posts": seenRecord(day, 99),
	})
	read := func(server *Server) (string, map[string]any) {
		var body struct {
			Fingerprint string         `json:"fingerprint"`
			PostsSeen   map[string]any `json:"posts_seen"`
			Decision    struct {
				Posts map[string]any `json:"posts"`
			} `json:"decision"`
		}
		response := deviceGet(server, "mac", "device-secret")
		if err := json.Unmarshal(response.Body.Bytes(), &body); err != nil || response.Code != http.StatusOK {
			t.Fatalf("%d %s", response.Code, response.Body)
		}
		if config.PostLimit.PerDay > 0 && (body.Decision.Posts["per_day"] != 100.0 || body.Decision.Posts["day"] != day) {
			t.Fatalf("decision posts = %v", body.Decision.Posts)
		}
		return body.Fingerprint, body.PostsSeen
	}
	print1, seen := read(server)
	devices, _ := seen["devices"].(map[string]any)
	if seen["day"] != day || len(devices) != 2 || devices["mac"] != 30.0 || devices["catchy"] != 12.0 {
		t.Fatalf("posts_seen = %v", seen)
	}
	// A post seen wakes no waiting device: the phone would never sleep.
	busier, _ := postsServer(t, config, map[string][]store.ObservationView{"telemetry-desktop:mac:posts": seenRecord(day, 90)})
	if print2, _ := read(busier); print1 != print2 {
		t.Error("the count changes the fingerprint")
	}
	// Yesterday's count is not today's.
	stale, _ := postsServer(t, config, map[string][]store.ObservationView{"telemetry-desktop:mac:posts": seenRecord("2020-01-01", 90)})
	if _, seen := read(stale); len(seen["devices"].(map[string]any)) != 0 {
		t.Errorf("an old day counts: %v", seen)
	}
	config.PostLimit = policy.PostLimit{}
	without, repository := postsServer(t, config, nil)
	if _, seen := read(without); seen != nil {
		t.Errorf("without a limit: %v", seen)
	}
	for _, source := range repository.queried {
		if strings.HasSuffix(source, ":posts") {
			t.Errorf("without a limit %s is read", source)
		}
	}
}

func TestThePanelSetsPostsADay(t *testing.T) {
	config := policy.Config{Timezone: "Europe/Istanbul", PostLimit: policy.PostLimit{PerDay: 100}}
	config = config.WithPostLimit(policy.PostLimit{PerDay: 200}, time.Now())
	server, repository := postsServer(t, config, nil)
	call := func(method, body string) (int, map[string]any) {
		request := httptest.NewRequest(method, "/v1/lock", strings.NewReader(body))
		request.Header.Set("Authorization", "Bearer owner")
		response := httptest.NewRecorder()
		server.ServeHTTP(response, request)
		reply := map[string]any{}
		json.Unmarshal(response.Body.Bytes(), &reply)
		return response.Code, reply
	}
	code, reply := call(http.MethodGet, "")
	if code != http.StatusOK || reply["post_limit"].(map[string]any)["per_day"] != 100.0 || reply["post_limit_next"].(map[string]any)["per_day"] != 200.0 || reply["post_limit_next_from"] == "" {
		t.Fatalf("%d %v", code, reply)
	}
	if code, reply := call(http.MethodPut, `{"post_limit":{"per_day":80}}`); code != http.StatusOK || repository.change.PostLimit == nil || repository.change.PostLimit.PerDay != 80 || repository.change.Bedtime != nil {
		t.Fatalf("%d %v %+v", code, reply, repository.change)
	}
	if code, _ := call(http.MethodPut, `{}`); code != http.StatusBadRequest {
		t.Fatalf("an empty change = %d", code)
	}
}
