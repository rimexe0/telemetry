package policy

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
)

func postsConfig() Config {
	return Config{Timezone: "Europe/Istanbul", Blocking: true, ClosedByDefault: true, PostLimit: PostLimit{PerDay: 100},
		Bedtime:      Bedtime{Enabled: true, Start: "23:00", End: "08:00"},
		Distractions: []TargetGroup{{ID: "social", Domains: []string{"x.com", "reddit.com"}}}}
}

func istanbul(t *testing.T, value string) time.Time {
	t.Helper()
	location, err := time.LoadLocation("Europe/Istanbul")
	if err != nil {
		t.Fatal(err)
	}
	at, err := time.ParseInLocation("2006-01-02 15:04", value, location)
	if err != nil {
		t.Fatal(err)
	}
	return at
}

func TestTheDaysPostsStartAgainInTheMorningNotAtMidnight(t *testing.T) {
	config := postsConfig()
	for at, day := range map[string]string{
		"2026-12-30 23:59": "2026-12-30",
		"2026-12-31 00:01": "2026-12-30",
		"2026-12-31 04:59": "2026-12-30",
		"2026-12-31 05:00": "2026-12-31",
		"2027-01-01 03:00": "2026-12-31",
	} {
		decision := Evaluate(config, 1, Facts{}, istanbul(t, at))
		if decision.Posts == nil || decision.Posts.Day != day || decision.Posts.PerDay != 100 {
			t.Errorf("%s: posts = %+v, want day %s", at, decision.Posts, day)
		}
	}
	// A device following the timeline offline changes the day on time.
	days := map[string]bool{}
	for _, segment := range Timeline(config, 1, Facts{}, istanbul(t, "2026-12-30 20:00"), istanbul(t, "2026-12-31 20:00")) {
		first, last := Evaluate(config, 1, Facts{}, segment.From), Evaluate(config, 1, Facts{}, segment.To.Add(-time.Second))
		if first.Posts.Day != segment.Decision.Posts.Day || last.Posts.Day != segment.Decision.Posts.Day {
			t.Errorf("segment %s-%s holds %s but runs from %s to %s", segment.From, segment.To, segment.Decision.Posts.Day, first.Posts.Day, last.Posts.Day)
		}
		days[segment.Decision.Posts.Day] = true
	}
	if len(days) != 2 {
		t.Errorf("days in the timeline = %v", days)
	}
}

func TestThePostLimitKeepsTheSitesClosedInTheDecision(t *testing.T) {
	config := postsConfig()
	// The sites stay in the blocked list, so a device that does not know
	// the limit closes them as before.
	decision := Evaluate(config, 1, Facts{}, istanbul(t, "2026-12-30 14:00"))
	if decision.Mode != ModeClosed || len(decision.Blocked.Domains) != 2 || decision.Posts == nil {
		t.Fatalf("got %+v", decision)
	}
	at := istanbul(t, "2026-12-30 14:00")
	emergency := Evaluate(config, 1, Facts{Emergency: &Emergency{StartedAt: at.Add(-time.Minute), Until: at.Add(time.Minute)}}, at)
	if emergency.Posts != nil {
		t.Error("the emergency unlock has no limit")
	}
	config.Blocking = false
	if ObserveOnly(config, decision).Posts != nil {
		t.Error("basic mode limits nothing")
	}
	config = postsConfig()
	config.PostLimit = PostLimit{}
	if raw, _ := json.Marshal(Evaluate(config, 1, Facts{}, at)); strings.Contains(string(raw), `"posts"`) {
		t.Errorf("without a limit a decision is as before: %s", raw)
	}
}

func TestRaisingThePostLimitWaitsForTheMorning(t *testing.T) {
	config := postsConfig()
	now := istanbul(t, "2026-12-30 22:30")
	morning := istanbul(t, "2026-12-31 08:00")
	for name, next := range map[string]PostLimit{"more": {PerDay: 300}, "off": {}} {
		changed := config.WithPostLimit(next, now)
		if changed.PostLimitAt(now) != config.PostLimit || changed.PostLimitAt(morning.Add(-time.Minute)) != config.PostLimit {
			t.Errorf("%s: applies before the morning", name)
		}
		if changed.PostLimitAt(morning) != next {
			t.Errorf("%s: does not apply in the morning: %+v", name, changed.PostLimitAt(morning))
		}
	}
	// Off and on again on the same evening gives no new posts.
	again := config.WithPostLimit(PostLimit{}, now).WithPostLimit(PostLimit{PerDay: 500}, now.Add(time.Minute))
	if again.PostLimitAt(now.Add(2*time.Minute)).PerDay != 100 {
		t.Errorf("off and on again = %+v", again.PostLimitAt(now.Add(2*time.Minute)))
	}
	if lower := config.WithPostLimit(PostLimit{PerDay: 50}, now); lower.PostLimitAt(now).PerDay != 50 || lower.PostLimitNext != nil {
		t.Error("fewer posts apply at once")
	}
	if first := (Config{Timezone: "Europe/Istanbul"}).WithPostLimit(PostLimit{PerDay: 100}, now); first.PostLimitAt(now).PerDay != 100 {
		t.Error("the first limit applies at once")
	}
	for _, wrong := range []int{-1, 1001} {
		config.PostLimit.PerDay = wrong
		if config.Normalize() == nil {
			t.Errorf("%d a day must be refused", wrong)
		}
	}
}

func TestPostSites(t *testing.T) {
	for host, want := range map[string]string{"x.com": "x.com", "www.x.com": "x.com", "mobile.twitter.com": "x.com", "old.reddit.com": "reddit.com",
		"www.reddit.com": "reddit.com", "netflix.com": "", "notx.com": "", "xreddit.com": "", "youtube.com": ""} {
		if got := PostSite(host); got != want {
			t.Errorf("%s = %q, want %q", host, got, want)
		}
	}
}

func TestSinglePagesAndTheHoldReachTheDecision(t *testing.T) {
	now := time.Date(2027, 1, 2, 9, 0, 0, 0, time.UTC)
	config := Config{Timezone: "Europe/Istanbul", Blocking: true, ClosedByDefault: true, PostLimit: PostLimit{PerDay: 1}}
	config = config.WithPostLimit(PostLimit{SinglePages: true}, now)
	if config.PostLimitNext != nil {
		t.Fatal("single pages only is stricter than one post a day and must hold at once")
	}
	if err := config.Normalize(); err != nil {
		t.Fatal(err)
	}
	if d := Evaluate(config, 1, Facts{}, now); !d.SinglePages || d.Posts != nil || d.HoldMinutes != 0 {
		t.Fatalf("got %+v", d)
	}
	config.SettingsLock = SettingsLock{Enabled: true, WaitMinutes: 1440, UnlockMinutes: 15}
	if d := Evaluate(config, 1, Facts{}, now); d.HoldMinutes != 1440 {
		t.Fatalf("the lock's wait is not held: %+v", d)
	}
	if later := config.WithPostLimit(PostLimit{PerDay: 1}, now); !later.PostLimitAt(now).SinglePages || later.PostLimitNext == nil {
		t.Fatal("feeds again must wait")
	}
	config.Blocking = false
	if d := ObserveOnly(config, Evaluate(config, 1, Facts{}, now)); d.SinglePages || d.HoldMinutes != 0 {
		t.Fatalf("basic mode closes nothing: %+v", d)
	}
}
