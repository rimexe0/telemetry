package collector

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
	"time"

	"github.com/rimexe0/telemetry/internal/desktop"
	"github.com/rimexe0/telemetry/internal/policy"
	"github.com/rimexe0/telemetry/internal/queue"
)

func TestBlocksLabelledAppsButNeverEssentialsOrSystem(t *testing.T) {
	work := policy.Decision{Mode: policy.ModeWork, Blocked: policy.Targets{MacApps: []string{"osu!"}}, AlwaysAllowed: policy.Targets{MacApps: []string{"Telegram"}}}
	cases := []struct {
		window desktop.Window
		want   bool
	}{
		{desktop.Window{App: "osu!", BundleID: "sh.ppy.osu"}, true},
		{desktop.Window{App: "OSU!"}, true},
		{desktop.Window{App: "T3 Code (Nightly)", BundleID: "com.t3tools.t3code"}, false},
	}
	for _, c := range cases {
		if got := Blocks(work, c.window); got != c.want {
			t.Fatalf("%+v = %v", c.window, got)
		}
	}
	gate := policy.Decision{Mode: policy.ModeGate, BlockAll: true, AlwaysAllowed: policy.Targets{MacApps: []string{"Telegram"}}}
	if !Blocks(gate, desktop.Window{App: "Helium"}) || Blocks(gate, desktop.Window{App: "Telegram"}) || Blocks(gate, desktop.Window{App: "Finder", BundleID: "com.apple.finder"}) {
		t.Fatal("a gate blocks everything except essentials and system apps")
	}
}

func TestDecisionAtFollowsTheTimelineAndToleratesASlowClock(t *testing.T) {
	start := time.Date(2026, 10, 1, 9, 0, 0, 0, time.UTC)
	timeline := []policy.Segment{
		{From: start, To: start.Add(time.Hour), Decision: policy.Decision{Mode: policy.ModeWork}},
		{From: start.Add(time.Hour), To: start.Add(2 * time.Hour), Decision: policy.Decision{Mode: policy.ModeLeisure}},
	}
	if d := DecisionAt(timeline, start.Add(90*time.Minute)); d == nil || d.Mode != policy.ModeLeisure {
		t.Fatalf("got %+v", d)
	}
	if d := DecisionAt(timeline, start.Add(-time.Minute)); d == nil || d.Mode != policy.ModeWork {
		t.Fatal("a clock a minute behind must still use the first segment")
	}
	if DecisionAt(timeline, start.Add(-time.Hour)) != nil || DecisionAt(timeline, start.Add(3*time.Hour)) != nil {
		t.Fatal("outside the timeline nothing is decided, so nothing is blocked")
	}
}

func TestSitesFollowDomainsAndSubdomains(t *testing.T) {
	work := policy.Decision{Mode: policy.ModeWork, Blocked: policy.Targets{Domains: []string{"x.com", "youtube.com"}}, AlwaysAllowed: policy.Targets{Domains: []string{"music.youtube.com"}}}
	for host, want := range map[string]bool{"x.com": true, "www.x.com": true, "m.youtube.com": true, "music.youtube.com": false, "github.com": false, "notx.com": false} {
		if got := BlocksSite(work, host); got != want {
			t.Fatalf("%s = %v, want %v", host, got, want)
		}
	}
	blocker := &Blocker{Credentials: &Credentials{BaseURL: "https://server.example.ts.net:8443"}}
	blocker.timeline = []policy.Segment{{From: time.Now().Add(-time.Minute), To: time.Now().Add(time.Hour), Decision: policy.Decision{Mode: policy.ModeGate, BlockAll: true, Reason: "Go outside first."}}}
	if !blocker.SiteDecision("x.com", "").Blocked || blocker.SiteDecision("server.example.ts.net", "").Blocked || blocker.SiteDecision("localhost", "").Blocked {
		t.Fatal("a gate blocks sites but never the Telemetry panel or localhost")
	}
	// Closed by default with one stream kept open: that page loads, the rest of the site does not.
	blocker.timeline[0].Decision = policy.Decision{Mode: policy.ModeClosed, Reason: "Distractions are closed.",
		Blocked: policy.Targets{Domains: []string{"youtube.com"}}, OpenAddresses: []string{"youtube.com/watch?v=rFZHOHl-L8A"}}
	if blocker.SiteDecision("www.youtube.com", "https://www.youtube.com/watch?v=rFZHOHl-L8A").Blocked ||
		!blocker.SiteDecision("www.youtube.com", "https://www.youtube.com/watch?v=other").Blocked || !blocker.SiteDecision("www.youtube.com", "").Blocked {
		t.Fatal("only the open address stays open")
	}
}

// A change on the server reaches the Mac through the waiting request, long
// before the next minute refresh.
func TestBlockerAppliesAChangeAsSoonAsItComes(t *testing.T) {
	answer := func(fingerprint, mode string) string {
		return `{"fingerprint":"` + fingerprint + `","timeline":[{"from":"2026-01-01T00:00:00Z","to":"2099-01-01T00:00:00Z","decision":{"mode":"` + mode + `"}}]}`
	}
	changed := make(chan struct{})
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Query().Get("wait") {
		case "":
			w.Write([]byte(answer("a", "leisure")))
		case "a":
			select {
			case <-changed:
				w.Write([]byte(answer("b", "closed")))
			case <-time.After(2 * time.Second):
				w.WriteHeader(http.StatusNotModified)
			}
		default:
			<-r.Context().Done()
		}
	}))
	defer server.Close()
	q, _ := queue.Open(filepath.Join(t.TempDir(), "q.sqlite3"))
	defer q.Close()
	host := Host{Queue: q, DeviceID: "mac"}
	blocker := &Blocker{Credentials: &Credentials{BaseURL: server.URL, DeviceID: "mac", Secret: "s"}, HTTP: &http.Client{Timeout: 15 * time.Second}}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	blocker.refresh(ctx, host)
	go blocker.watch(ctx, host)
	mode := func() string {
		blocker.mu.Lock()
		defer blocker.mu.Unlock()
		return DecisionAt(blocker.timeline, time.Now()).Mode
	}
	if mode() != "leisure" {
		t.Fatalf("first = %s", mode())
	}
	started := time.Now()
	close(changed)
	for mode() != "closed" {
		if time.Since(started) > time.Second {
			t.Fatal("the change did not arrive within a second")
		}
		time.Sleep(10 * time.Millisecond)
	}
}

func TestDistractionsOnlyNeverBlocksEverything(t *testing.T) {
	now := time.Now().UTC()
	decision := policy.Decision{Mode: policy.ModeMorning, BlockAll: true, Blocked: policy.Targets{Domains: []string{"x.com"}}}
	body, _ := json.Marshal(map[string]any{"timeline": []policy.Segment{{From: now.Add(-time.Minute), To: now.Add(time.Hour), Decision: decision}}})
	for _, only := range []bool{false, true} {
		blocker := &Blocker{DistractionsOnly: only}
		if err := blocker.load(body, now); err != nil {
			t.Fatal(err)
		}
		if !blocker.SiteDecision("x.com", "x.com/home").Blocked {
			t.Fatalf("distractions only %v: a distraction was not blocked", only)
		}
		if blocked := blocker.SiteDecision("github.com", "github.com/rimexe0").Blocked; blocked == only {
			t.Fatalf("distractions only %v: github.com blocked = %v", only, blocked)
		}
	}
}

type lockPlatform struct {
	idle   time.Duration
	locked bool
}

func (p *lockPlatform) ActiveWindow() (desktop.Window, bool, error) {
	return desktop.Window{}, false, nil
}
func (p *lockPlatform) IdleTime() (time.Duration, error) { return p.idle, nil }
func (p *lockPlatform) ScreenLocked() (bool, error)      { return p.locked, nil }
func (p *lockPlatform) CanReadTitles(bool) bool          { return false }

func TestBedtimeLocksTheScreenOnlyWhenSomeoneUsesIt(t *testing.T) {
	q, err := queue.Open(filepath.Join(t.TempDir(), "q.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	defer q.Close()
	host := Host{Queue: q, DeviceID: "mac"}
	now := time.Now().UTC()
	locks := 0
	blocker := &Blocker{Lock: func() error { locks++; return nil }}
	body, _ := json.Marshal(map[string]any{"timeline": []policy.Segment{{From: now.Add(-time.Minute), To: now.Add(time.Hour), Decision: policy.Decision{Mode: policy.ModeBedtime, LockScreen: true}}}})
	if err := blocker.load(body, now); err != nil {
		t.Fatal(err)
	}
	platform := &lockPlatform{idle: 10 * time.Minute}
	if !blocker.lockScreen(context.Background(), host, platform, now) || locks != 0 {
		t.Fatalf("locked an unused computer: %d", locks)
	}
	platform.idle = 2 * time.Second
	blocker.lockScreen(context.Background(), host, platform, now)
	blocker.lockScreen(context.Background(), host, platform, now.Add(time.Second))
	if locks != 1 {
		t.Fatalf("locks = %d, want one", locks)
	}
	platform.locked = true
	blocker.lockScreen(context.Background(), host, platform, now.Add(10*time.Second))
	if locks != 1 {
		t.Fatalf("locked a locked screen: %d", locks)
	}
	blocker.timeline = nil
	if blocker.lockScreen(context.Background(), host, platform, now) {
		t.Fatal("no decision asks for a lock")
	}
}

func TestBrowserWithoutAWorkingExtensionIsHiddenWhileSitesAreBlocked(t *testing.T) {
	q, err := queue.Open(filepath.Join(t.TempDir(), "q.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	defer q.Close()
	host := Host{Queue: q, DeviceID: "mac"}
	hidden, opened := []string{}, []string{}
	blocker := &Blocker{
		Hide:            func(title, _ string, _ int) { hidden = append(hidden, title) },
		OpenExtensions:  func(id string) error { opened = append(opened, id); return nil },
		AppOfConnection: func(string) (string, error) { return "net.imput.helium", nil },
	}
	decision := policy.Decision{Mode: policy.ModeClosed, RequireExtensionSeconds: 60, Blocked: policy.Targets{Domains: []string{"x.com"}}}
	helium := desktop.Window{App: "Helium", BundleID: "net.imput.helium", Title: "GitHub", PID: 40}
	// Helium was first seen two minutes ago, so check-ins made now are fresh.
	start := time.Now().Add(-2 * time.Minute)
	ctx := context.Background()

	if blocker.hideBrowser(ctx, host, helium, decision, start) {
		t.Fatal("hidden before its minute to start")
	}
	// Linux browsers do not open their Extensions page for another program.
	pages := 1
	if runtime.GOOS == "linux" {
		pages = 0
	}
	if !blocker.hideBrowser(ctx, host, helium, decision, start.Add(61*time.Second)) || len(opened) != pages || len(hidden) != 1 {
		t.Fatalf("no extension after a minute: hidden %v, opened %v", hidden, opened)
	}
	// Its Extensions page stays usable.
	page := helium
	page.Title = "Extensions - Helium - You"
	if blocker.hideBrowser(ctx, host, page, decision, start.Add(62*time.Second)) {
		t.Fatal("the Extensions page was hidden")
	}
	// A menu opened from it has no title and stays too.
	menu := helium
	menu.Title = ""
	if blocker.hideBrowser(ctx, host, menu, decision, start.Add(63*time.Second)) {
		t.Fatal("a menu on the Extensions page was hidden")
	}
	// Running but not allowed in private windows still hides it.
	no, yes := false, true
	blocker.ExtensionCheckIn("127.0.0.1:50000", &no)
	if !blocker.hideBrowser(ctx, host, helium, decision, time.Now()) {
		t.Fatal("not allowed in private windows, yet not hidden")
	}
	blocker.ExtensionCheckIn("127.0.0.1:50000", &yes)
	if blocker.hideBrowser(ctx, host, helium, decision, time.Now()) {
		t.Fatal("hidden although its extension runs")
	}
	// Once its extension reports tabs, a window showing a tab no copy
	// reported, such as one from a profile without the extension, is hidden
	// after a short grace; a reported one stays.
	now := time.Now()
	blocker.ExtensionTabs("127.0.0.1:50000", []string{"GitHub"})
	own := helium
	own.Title = "GitHub - Helium - You"
	if blocker.hideBrowser(ctx, host, own, decision, now) {
		t.Fatal("a window of the profile with the extension was hidden")
	}
	other := helium
	other.Title = "Reddit - Helium - Other"
	if blocker.hideBrowser(ctx, host, other, decision, now.Add(time.Second)) {
		t.Fatal("hidden before the report could arrive")
	}
	if !blocker.hideBrowser(ctx, host, other, decision, now.Add(12*time.Second)) {
		t.Fatal("a window of a profile without the extension was not hidden")
	}
	tools := helium
	tools.Title = "DevTools - github.com/"
	if blocker.hideBrowser(ctx, host, tools, decision, now.Add(30*time.Second)) {
		t.Fatal("developer tools were hidden")
	}
	if blocker.hideBrowser(ctx, host, own, decision, now.Add(13*time.Second)) {
		t.Fatal("the profile with the extension stayed hidden")
	}
	blocker.ExtensionCheckIn("127.0.0.1:50000", &yes)
	// Quiet longer than allowed hides it again.
	if !blocker.hideBrowser(ctx, host, helium, decision, time.Now().Add(61*time.Second)) {
		t.Fatal("a quiet extension was not noticed")
	}
	// A browser that cannot run the extension is hidden once its minute is up.
	safari := desktop.Window{App: "Safari", BundleID: "com.apple.Safari", Title: "Apple", PID: 41}
	blocker.hideBrowser(ctx, host, safari, decision, start)
	if !blocker.hideBrowser(ctx, host, safari, decision, start.Add(61*time.Second)) {
		t.Fatal("Safari was not hidden")
	}
	// Ardia is a Chromium browser and is hidden until its extension checks in.
	ardia := desktop.Window{App: "Ardia", BundleID: "com.ardia.browser", Title: "Home / X", PID: 43}
	blocker.hideBrowser(ctx, host, ardia, decision, start)
	if !blocker.hideBrowser(ctx, host, ardia, decision, start.Add(61*time.Second)) {
		t.Fatal("Ardia without the extension was not hidden")
	}
	// Nothing is asked when sites are not blocked, or for other apps.
	free := policy.Decision{Mode: policy.ModeLeisure}
	if blocker.hideBrowser(ctx, host, helium, free, start.Add(time.Hour)) {
		t.Fatal("hidden in free time")
	}
	notes := desktop.Window{App: "Notes", BundleID: "com.apple.Notes", PID: 42}
	if blocker.hideBrowser(ctx, host, notes, decision, start.Add(time.Hour)) {
		t.Fatal("a non-browser was hidden")
	}
}

func TestExtensionsPageIsRecognisedByItsTitle(t *testing.T) {
	for title, want := range map[string]bool{
		"Extensions":                true,
		"Extensions - Helium - You": true,
		"Extensions - Part of group work - Helium - You": true,
		"chrome://extensions":                            true,
		"chrome://extensions/?id=abc":                    true,
		"Uzantılar - Helium - You":                       true,
		"Extensions - Telemetry - Helium - You":          true,
		"Extensions - YouTube - Helium - You":            false,
		"Extensions for VS Code - Helium - You":          false,
		"GitHub - Helium - You":                          false,
	} {
		if got := extensionsPage(title, "Helium", false); got != want {
			t.Errorf("%q: %v, want %v", title, got, want)
		}
	}
	for title, want := range map[string]bool{
		"Add-ons Manager":                             true,
		"Add-ons Manager — LibreWolf":                 true,
		"Add-ons Manager — Private Browsing":          true,
		"Eklenti Yöneticisi":                          true,
		"Eklentiler — LibreWolf":                      true,
		"about:addons":                                true,
		"Advanced Preferences":                        true,
		"Advanced Preferences — LibreWolf":            true,
		"Advanced Preferences — Private Browsing":     true,
		"Gelişmiş Tercihler — LibreWolf":              true,
		"about:config":                                true,
		"about:config — LibreWolf":                    true,
		"Advanced Preferences for Mail — LibreWolf":   false,
		"about:configuration guide — LibreWolf":       false,
		"Add-ons Manager for Thunderbird — LibreWolf": false,
		"Extensions":                                  false,
		"GitHub — LibreWolf":                          false,
		"chrome://extensions":                         false,
	} {
		if got := extensionsPage(title, "LibreWolf", true); got != want {
			t.Errorf("LibreWolf %q: %v, want %v", title, got, want)
		}
	}
}

// LibreWolf runs the Firefox package; Firefox itself only a signed one.
func TestLibreWolfIsCoveredByItsExtension(t *testing.T) {
	q, err := queue.Open(filepath.Join(t.TempDir(), "q.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	defer q.Close()
	host := Host{Queue: q, DeviceID: "mac"}
	hidden, reasons, opened := []string{}, []string{}, []string{}
	signed := false
	blocker := &Blocker{
		Hide:            func(title, reason string, _ int) { hidden = append(hidden, title); reasons = append(reasons, reason) },
		OpenExtensions:  func(id string) error { opened = append(opened, id); return nil },
		AppOfConnection: func(string) (string, error) { return "net.librewolf.librewolf", nil },
		FirefoxSigned:   func() bool { return signed },
	}
	decision := policy.Decision{Mode: policy.ModeClosed, RequireExtensionSeconds: 60, Blocked: policy.Targets{Domains: []string{"x.com"}}}
	librewolf := desktop.Window{App: "LibreWolf", BundleID: "net.librewolf.librewolf", Title: "GitHub", PID: 50}
	start := time.Now().Add(-2 * time.Minute)
	ctx := context.Background()
	blocker.hideBrowser(ctx, host, librewolf, decision, start)
	if !blocker.hideBrowser(ctx, host, librewolf, decision, start.Add(61*time.Second)) || !strings.Contains(reasons[0], "Add-ons page") && runtime.GOOS != "linux" {
		t.Fatalf("no extension after a minute: %v", reasons)
	}
	page := librewolf
	page.Title = "Add-ons Manager"
	if blocker.hideBrowser(ctx, host, page, decision, start.Add(62*time.Second)) {
		t.Fatal("the Add-ons page was hidden")
	}
	yes := true
	blocker.ExtensionCheckIn("127.0.0.1:50001", &yes)
	if blocker.hideBrowser(ctx, host, librewolf, decision, time.Now()) {
		t.Fatal("hidden although its extension runs")
	}
	// Firefox puts " — LibreWolf" after the tab's title on Linux.
	now := time.Now()
	blocker.ExtensionTabs("127.0.0.1:50001", []string{"GitHub"})
	own := librewolf
	own.Title = "GitHub — LibreWolf"
	if blocker.hideBrowser(ctx, host, own, decision, now.Add(12*time.Second)) {
		t.Fatal("a window of the profile with the extension was hidden")
	}
	library := librewolf
	library.Title = "Library"
	if blocker.hideBrowser(ctx, host, library, decision, now.Add(30*time.Second)) {
		t.Fatal("the Library window was hidden")
	}

	// Firefox itself cannot install an unsigned package, so it is left alone
	// until there is a signed one (owner 2027-01-02).
	firefox := desktop.Window{App: "Firefox", BundleID: "org.mozilla.firefox", Title: "Apple", PID: 51}
	blocker.hideBrowser(ctx, host, firefox, decision, start)
	before := len(opened)
	if blocker.hideBrowser(ctx, host, firefox, decision, start.Add(61*time.Second)) || len(opened) != before {
		t.Fatalf("unsigned Firefox was hidden: %v, opened %v", reasons[len(reasons)-1], opened)
	}
	signed = true
	firefox.PID = 52
	blocker.hideBrowser(ctx, host, firefox, decision, start)
	if !blocker.hideBrowser(ctx, host, firefox, decision, start.Add(61*time.Second)) {
		t.Fatal("Firefox without the signed extension it can install was not hidden")
	}
}

func TestWindDownGrayscaleOnlyUndoesWhatItTurnedOn(t *testing.T) {
	q, err := queue.Open(filepath.Join(t.TempDir(), "q.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	defer q.Close()
	host := Host{Queue: q, DeviceID: "mac"}
	screen := false
	asked := 0
	blocker := &Blocker{GetGrayscale: func() (bool, error) { return screen, nil }, SetGrayscale: func(on bool) error { screen = on; return nil },
		Prompt: func(string, string, []string, time.Duration) int { asked++; return 1 }, async: func(f func()) { f() }}
	now := time.Now().UTC()
	load := func(gray bool) {
		body, _ := json.Marshal(map[string]any{"timeline": []policy.Segment{{From: now.Add(-time.Minute), To: now.Add(time.Hour), Decision: policy.Decision{Mode: policy.ModeClosed, Grayscale: gray}}}})
		if err := blocker.load(body, now); err != nil {
			t.Fatal(err)
		}
	}
	ctx := context.Background()
	load(true)
	blocker.grayscale(ctx, host, now)
	if !screen {
		t.Fatal("not gray in the wind-down")
	}
	load(false)
	blocker.grayscale(ctx, host, now)
	if screen {
		t.Fatal("still gray after the wind-down")
	}
	// Switched off during the wind-down, the owner is asked, and "Switch
	// back" puts it back.
	load(true)
	blocker.grayscale(ctx, host, now)
	screen = false
	blocker.grayscale(ctx, host, now)
	if !screen || asked != 1 {
		t.Fatalf("switched off in the wind-down: back on %v, asked %d times", screen, asked)
	}
	load(false)
	blocker.grayscale(ctx, host, now)
	if screen {
		t.Fatal("still gray after the wind-down")
	}
	// The owner's own grayscale stays on.
	screen = true
	load(true)
	blocker.grayscale(ctx, host, now)
	load(false)
	blocker.grayscale(ctx, host, now)
	if !screen {
		t.Fatal("turned off the owner's own grayscale")
	}
	// A restart remembers that it turned the filter on.
	screen = false
	load(true)
	blocker.grayscale(ctx, host, now)
	restarted := &Blocker{GetGrayscale: blocker.GetGrayscale, SetGrayscale: blocker.SetGrayscale, Prompt: blocker.Prompt, async: blocker.async}
	body, _ := json.Marshal(map[string]any{"timeline": []policy.Segment{{From: now.Add(-time.Minute), To: now.Add(time.Hour), Decision: policy.Decision{Mode: policy.ModeClosed}}}})
	_ = restarted.load(body, now)
	restarted.grayscale(ctx, host, now)
	if screen {
		t.Fatal("a restart left the screen gray")
	}
}

func TestDecisionChangeWakesWaiters(t *testing.T) {
	now := time.Date(2026, 11, 4, 12, 0, 0, 0, time.UTC)
	blocker := &Blocker{timeline: []policy.Segment{
		{From: now.Add(-time.Hour), To: now.Add(time.Hour), Decision: policy.Decision{Mode: policy.ModeClosed}},
		{From: now.Add(time.Hour), To: now.Add(2 * time.Hour), Decision: policy.Decision{Mode: "open"}},
	}}
	blocker.tellDecisionChange(now)
	next := blocker.Changes()
	blocker.tellDecisionChange(now.Add(time.Minute))
	select {
	case <-next:
		t.Fatal("nothing changed, but waiters were woken")
	default:
	}
	// The clock reaches the next segment.
	blocker.tellDecisionChange(now.Add(time.Hour))
	select {
	case <-next:
	default:
		t.Fatal("the clock changed the decision, but waiters were not woken")
	}
	// A new answer changes it too.
	next = blocker.Changes()
	blocker.mu.Lock()
	blocker.timeline[1].Decision.Reason = "new rule"
	blocker.mu.Unlock()
	blocker.tellDecisionChange(now.Add(time.Hour))
	select {
	case <-next:
	default:
		t.Fatal("a new answer changed the decision, but waiters were not woken")
	}
}
