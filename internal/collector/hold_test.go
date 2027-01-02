package collector

import (
	"context"
	"encoding/json"
	"testing"
	"time"

	"github.com/rimexe0/telemetry/internal/desktop"
	"github.com/rimexe0/telemetry/internal/policy"
)

func singleBlocker(mode string) *Blocker {
	decision := policy.Decision{Mode: mode, Reason: "Distractions are closed.", SinglePages: true,
		Blocked: policy.Targets{Domains: []string{"x.com", "reddit.com", "youtube.com", "nhentai.net"}}, AlwaysAllowed: policy.Targets{Domains: []string{"music.youtube.com"}}}
	b := &Blocker{}
	b.timeline = []policy.Segment{{From: time.Now().Add(-time.Minute), To: time.Now().Add(time.Hour), Decision: decision}}
	b.distractions = decision.Blocked.Domains
	return b
}

func TestSinglePagesCloseEveryFeed(t *testing.T) {
	b := singleBlocker(policy.ModeClosed)
	for address, want := range map[string]string{
		"https://x.com/home":                                 "closed",
		"https://x.com/":                                     "closed",
		"https://x.com/search?q=a":                           "closed",
		"https://x.com/someone":                              "closed",
		"https://x.com/someone/media":                        "closed",
		"https://x.com/someone/status/123/likes":             "closed",
		"https://x.com/someone/status/123":                   "x",
		"https://x.com/someone/status/123/photo/1":           "x",
		"https://x.com/i/web/status/123":                     "x",
		"https://twitter.com/someone/status/123?s=20":        "x",
		"https://www.reddit.com/":                            "closed",
		"https://www.reddit.com/r/learnart/":                 "closed",
		"https://www.reddit.com/search/?q=a":                 "closed",
		"https://www.reddit.com/r/learnart/comments/1abc/x/": "reddit",
		"https://www.youtube.com/":                           "youtube",
		"https://www.youtube.com/results?search_query=a":     "youtube",
		"https://www.youtube.com/shorts/abcdef":              "closed",
		"https://www.youtube.com/feed/subscriptions":         "closed",
		"https://www.youtube.com/@someone":                   "closed",
		"https://www.youtube.com/watch?v=abc":                "youtube",
		"https://nhentai.net/g/1/":                           "closed",
		"https://music.youtube.com/":                         "open",
		"https://accounts.youtube.com/accounts/SetSID":       "open",
		"https://github.com/":                                "open",
	} {
		d := b.SiteDecision(hostOf(address), address)
		got := "open"
		if d.Blocked {
			got = "closed"
			if d.Trim != "" {
				got = d.Trim
			}
		}
		if got != want {
			t.Errorf("%s is %s, want %s", address, got, want)
		}
	}
}

func hostOf(address string) string {
	rest := address[len("https://"):]
	for i := range rest {
		if rest[i] == '/' {
			return rest[:i]
		}
	}
	return rest
}

func TestSinglePagesFollowTheOtherRules(t *testing.T) {
	post := "https://x.com/someone/status/123"
	if d := singleBlocker(policy.ModeBedtime).SiteDecision("x.com", post); !d.Blocked || d.Trim != "" || d.Reason != "Distractions are closed." {
		t.Errorf("bedtime keeps the whole site closed: %+v", d)
	}
	// An opening the owner waited for lifts the site's block.
	b := singleBlocker(policy.ModeClosed)
	b.timeline[0].Decision.Blocked.Domains = []string{"reddit.com"}
	if d := b.SiteDecision("x.com", "https://x.com/home"); d.Blocked {
		t.Errorf("an opening was ignored: %+v", d)
	}
	// Without a label the feeds are closed all the same.
	b.distractions = []string{"reddit.com"}
	if d := b.SiteDecision("x.com", "https://x.com/home"); !d.Blocked || d.Trim != "" {
		t.Errorf("an unlabelled feed is open: %+v", d)
	}
	if d := b.SiteDecision("x.com", post); d.Trim != "x" {
		t.Errorf("an unlabelled post: %+v", d)
	}
}

func TestTheLastDecisionIsHeldWithoutTheServer(t *testing.T) {
	now := time.Now()
	b := singleBlocker(policy.ModeClosed)
	b.timeline[0].To = now
	if b.decisionAt(now.Add(time.Minute)) != nil {
		t.Fatal("without a waiting lock the end of the answer opens everything, as before")
	}
	b.timeline[0].Decision.HoldMinutes = 1440
	if d := b.decisionAt(now.Add(23 * time.Hour)); d == nil || d.Mode != policy.ModeClosed {
		t.Fatal("not held for the lock's wait")
	}
	if b.decisionAt(now.Add(24*time.Hour+time.Minute)) != nil {
		t.Fatal("held past the lock's wait")
	}
}

func TestSettingTheClockAheadEndsNoBlock(t *testing.T) {
	server := time.Date(2027, 1, 2, 9, 0, 0, 0, time.UTC)
	local, up := server.Add(20*time.Second), 5*time.Hour
	b := &Blocker{}
	b.clock.Local = func() time.Time { return local }
	b.clock.Uptime = func() (time.Duration, bool) { return up, true }
	if !b.now().Equal(local) {
		t.Fatal("before an answer this computer's clock is used")
	}
	body, _ := json.Marshal(map[string]any{"generated_at": server, "timeline": []policy.Segment{{From: server, To: server.Add(time.Hour), Decision: policy.Decision{Mode: policy.ModeClosed}}}})
	if err := b.load(body, local); err != nil {
		t.Fatal(err)
	}
	if !b.now().Equal(local) {
		t.Fatal("a clock a few seconds off is still used")
	}
	// Ten minutes later, with the clock set nine days ahead.
	up += 10 * time.Minute
	local = local.Add(9 * 24 * time.Hour)
	if got := b.now(); !got.Equal(server.Add(10 * time.Minute)) {
		t.Fatalf("now is %s", got)
	}
	if d := b.decisionAt(b.now()); d == nil || d.Mode != policy.ModeClosed {
		t.Fatal("setting the clock ahead opened everything")
	}
	// After a restart of the computer its uptime starts again.
	up = time.Minute
	if !b.now().Equal(local) {
		t.Fatal("an uptime from before a restart was used")
	}
}

func TestUptimeCounts(t *testing.T) {
	first, ok := desktop.Uptime()
	if !ok {
		t.Skip("no uptime on this system")
	}
	time.Sleep(20 * time.Millisecond)
	if second, _ := desktop.Uptime(); second-first < 15*time.Millisecond || second-first > 5*time.Second {
		t.Fatalf("uptime went from %s to %s", first, second)
	}
}

func TestFirefoxIsNotHiddenWhileItsExtensionIsNotSigned(t *testing.T) {
	hidden := 0
	b := &Blocker{Hide: func(string, string, int) { hidden++ }, OpenExtensions: func(string) error { return nil }}
	decision := policy.Decision{Mode: policy.ModeClosed, RequireExtensionSeconds: 30, Blocked: policy.Targets{Domains: []string{"x.com"}}}
	firefox := desktop.Window{App: "Firefox", BundleID: "org.mozilla.firefox", Title: "GitHub", PID: 50}
	start := time.Now().Add(-time.Hour)
	for _, signed := range []func() bool{nil, func() bool { return false }} {
		b.FirefoxSigned = signed
		b.hideBrowser(context.Background(), Host{}, firefox, decision, start)
		if b.hideBrowser(context.Background(), Host{}, firefox, decision, start.Add(10*time.Minute)) || hidden != 0 {
			t.Fatal("Firefox was hidden for an extension it cannot install")
		}
	}
}

// The whole way from the saved settings to what a page gets: the settings as
// the server holds them, its answer as JSON, and this collector's decision,
// days later too.
func TestSavedSettingsReachThePagesForAWeek(t *testing.T) {
	var config policy.Config
	if err := json.Unmarshal([]byte(`{"timezone":"Europe/Istanbul","blocking":true,"closed_by_default":true,
		"distractions":[{"id":"d","label":"distraction","android_packages":["com.twitter.android"],"mac_apps":[],"domains":["x.com","reddit.com","youtube.com","nhentai.net","pawchive.pw"]}],
		"essentials":[{"id":"e","label":"essential","mac_apps":["osu!"],"domains":["music.youtube.com"]}],
		"post_limit":{"per_day":1,"single_pages":true},"settings_lock":{"enabled":true,"unlock_minutes":15,"wait_minutes":1440},
		"emergency_minutes":10,"extension":{"enabled":true,"quiet_seconds":30}}`), &config); err != nil {
		t.Fatal(err)
	}
	if err := config.Normalize(); err != nil {
		t.Fatal(err)
	}
	now := time.Now()
	timeline := policy.ObserveTimeline(config, policy.Timeline(config, 1, policy.Facts{}, now.Add(-10*time.Minute), now.Add(7*24*time.Hour)))
	body, err := json.Marshal(map[string]any{"fingerprint": "a", "generated_at": now, "timeline": timeline})
	if err != nil {
		t.Fatal(err)
	}
	b := &Blocker{}
	if err := b.load(body, now); err != nil {
		t.Fatal(err)
	}
	up := 100 * time.Hour
	b.clock.Uptime = func() (time.Duration, bool) { return up, true }
	b.clock.set(now)
	for _, step := range []struct {
		after time.Duration
		held  bool
	}{{0, true}, {6 * 24 * time.Hour, true}, {7*24*time.Hour + 23*time.Hour, true}, {8*24*time.Hour + time.Hour, false}} {
		up = 100*time.Hour + step.after
		for address, trim := range map[string]string{"https://x.com/home": "", "https://x.com/artist/status/1": "x", "https://www.reddit.com/": "",
			"https://www.reddit.com/r/learnart/comments/1abc/x/": "reddit", "https://www.youtube.com/": "youtube", "https://www.youtube.com/shorts/abc": "", "https://www.youtube.com/watch?v=abc": "youtube",
			"https://nhentai.net/": "", "https://pawchive.pw/post": ""} {
			if d := b.SiteDecision(hostOf(address), address); d.Blocked != step.held || (step.held && d.Trim != trim) {
				t.Errorf("after %s %s: %+v", step.after, address, d)
			}
		}
		for _, address := range []string{"https://music.youtube.com/", "https://github.com/", "https://accounts.youtube.com/"} {
			if d := b.SiteDecision(hostOf(address), address); d.Blocked {
				t.Errorf("after %s %s is closed: %+v", step.after, address, d)
			}
		}
		b.mu.Lock()
		decision := b.decisionAt(b.now())
		b.mu.Unlock()
		if decision != nil && Blocks(*decision, desktop.Window{App: "osu!"}) {
			t.Errorf("after %s osu! is closed", step.after)
		}
	}
	status := b.BrowserStatus()
	if status.Connected {
		t.Error("past the hold nothing is decided any more")
	}
}
