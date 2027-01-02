package collector

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/rimexe0/telemetry/internal/awserver"
	"github.com/rimexe0/telemetry/internal/changes"
	"github.com/rimexe0/telemetry/internal/desktop"
	"github.com/rimexe0/telemetry/internal/model"
	"github.com/rimexe0/telemetry/internal/policy"
)

// Credentials are a paired device's server credentials.
type Credentials struct {
	BaseURL  string
	DeviceID string
	Secret   string
}

// Blocker hides apps the approved policy blocks right now and shows the
// reason in a small notice; it never covers the screen or quits an app. It follows the server's decision timeline and keeps
// following the cached one offline; without a current timeline it blocks
// nothing.
type Blocker struct {
	Credentials *Credentials
	HTTP        *http.Client
	// OnNow, when set, receives each fresh /v1/device/now answer.
	OnNow func(body []byte)
	// DistractionsOnly blocks only what is labelled a distraction, never
	// everything but the essentials, for a machine agents also use (owner
	// request 2026-10-26).
	DistractionsOnly bool
	// Lock locks the screen; desktop.LockScreen when unset.
	Lock func() error
	// OpenExtensions opens a browser's Extensions page; AppOfConnection
	// finds the app behind an extension's request. Both default to the
	// desktop package.
	OpenExtensions func(bundleID string) error
	Hide           func(title, reason string, pid int)
	// FirefoxSigned reports whether the kept Firefox package carries
	// Mozilla's signature, without which Firefox itself cannot install it
	// (LibreWolf can). Unset means it does not.
	FirefoxSigned func() bool
	// GetGrayscale and SetGrayscale read and set the screen's grayscale
	// filter; both default to the desktop package.
	GetGrayscale func() (bool, error)
	SetGrayscale func(bool) error
	// Prompt shows the grayscale notice and returns the option chosen, or
	// -1; desktop.Prompt when unset.
	Prompt func(title, detail string, options []string, timeout time.Duration) int
	// async runs the notice and the reports beside the sampling loop; tests
	// run them in place.
	async           func(func())
	gray            grayscaleState
	AppOfConnection func(remote string) (string, error)
	extensions      extensionState
	// owner is the panel session the main window's owner routes use.
	owner ownerSession

	health    Health
	mu        sync.Mutex
	timeline  []policy.Segment
	fetchedAt time.Time
	// fingerprint is the server's for the answer in use; a waiting request
	// returns when it changes.
	fingerprint string
	// decisionKey is the decision in force when last compared; decisionFeed
	// tells the browser extension when it changes.
	decisionKey  string
	decisionFeed *changes.Feed
	blocking     string
	lastBlock    string
	lastLock     time.Time
	// host is set by Run; site checks record blocks through it.
	host      *Host
	lastSites map[string]bool
	// budgetRaw is the last answer's budget field as sent, for the
	// extension; budget is the part the collector reads itself.
	budgetRaw json.RawMessage
	budget    budgetState
	// distractions are the sites the timeline closes outside distraction
	// times, for the extension's counter.
	distractions []string
	// raw is the answer in use as the server sent it, for the menu bar app.
	raw []byte
	// seen is what was in front lately, and lastSite the site the browser
	// extension last asked about, for offering an earlier session start.
	seen     seenLog
	lastSite string
	targets  taskTargets
	// posts are the social media posts shown today.
	posts postCount
	// clock tells the time by the server, whatever this computer's clock says.
	clock serverClock
}

const (
	blockerCursor = "blocker:device_now"
	// clockTolerance lets a clock slightly behind the server's still use the
	// first segment.
	clockTolerance = 10 * time.Minute
	ownBundleID    = "cyou.rime.telemetry.desktop"
	// lockInputWithin is how recent input must be for the computer to count
	// as in use; lockEvery spaces the locks.
	lockInputWithin = 30 * time.Second
	lockEvery       = 5 * time.Second
)

// macSystemSafe stay usable even when a gate blocks everything else.
var macSystemSafe = map[string]bool{
	ownBundleID: true, "com.apple.finder": true, "com.apple.systempreferences": true, "com.apple.loginwindow": true,
	"com.apple.dock": true, "com.apple.Spotlight": true, "com.apple.controlcenter": true, "com.apple.SecurityAgent": true,
	"com.apple.accessibility.universalAccessAuthWarn": true, "com.apple.ScreenSaver.Engine": true,
}

func (*Blocker) Name() string { return "blocker" }

func (b *Blocker) Status() map[string]any {
	status := b.health.Fields()
	b.mu.Lock()
	defer b.mu.Unlock()
	if !b.fetchedAt.IsZero() {
		status["decisions_fetched_at"] = b.fetchedAt.UTC()
	}
	status["blocking"] = b.blocking
	status["block_screen"] = desktop.BlockScreenSupported()
	if b.gray.screen != "" {
		status["grayscale"] = b.gray.screen
	}
	if b.gray.declined {
		status["grayscale_declined"] = true
	}
	if b.gray.pending != "" {
		status["grayscale_report_pending"] = b.gray.pending
	}
	// Which browsers' extensions checked in, for telling why one is hidden.
	extensions := map[string]any{}
	for bundle, seen := range b.extensions.seen {
		entry := map[string]any{"last_check_in": seen.UTC()}
		if incognito, said := b.extensions.incognito[bundle]; said {
			entry["private_windows"] = incognito
		}
		extensions[bundle] = entry
	}
	status["extensions"] = extensions
	if b.extensions.lastError != "" {
		status["extension_check_in_error"] = b.extensions.lastError
	}
	return status
}

func (b *Blocker) Run(ctx context.Context, host Host) error {
	if b.HTTP == nil {
		b.HTTP = &http.Client{Timeout: 15 * time.Second}
	}
	platform, err := desktop.NewPlatform()
	if err != nil {
		return err
	}
	b.mu.Lock()
	b.host, b.lastSites = &host, map[string]bool{}
	b.mu.Unlock()
	if cached, ok, err := host.Queue.LoadCursor(ctx, blockerCursor); err == nil && ok {
		b.load([]byte(cached), time.Time{})
	}
	b.loadPosts(ctx, host)
	refresh := time.NewTicker(time.Minute)
	defer refresh.Stop()
	sample := time.NewTicker(time.Second)
	defer sample.Stop()
	b.refresh(ctx, host)
	// A change made by the assistant or the owner arrives through a waiting
	// request at once; the minute refresh keeps what is on screen current.
	go b.watch(ctx, host)
	for {
		select {
		case <-ctx.Done():
			desktop.HideBlock()
			return nil
		case <-refresh.C:
			b.sendPosts(ctx, host, time.Now())
			b.refresh(ctx, host)
		case <-sample.C:
			now := b.now()
			b.tellDecisionChange(now)
			b.grayscale(ctx, host, now)
			if b.lockScreen(ctx, host, platform, now) {
				continue
			}
			window, ok, err := platform.ActiveWindow()
			if err != nil || !ok {
				continue
			}
			b.enforce(ctx, host, window, b.now())
		}
	}
}

// tellDecisionChange wakes whoever waits on Changes when the decision in force
// differs from the last one seen, whether a new answer or the clock changed
// it.
func (b *Blocker) tellDecisionChange(now time.Time) {
	b.mu.Lock()
	defer b.mu.Unlock()
	key, _ := json.Marshal(b.decisionAt(now))
	if string(key) == b.decisionKey {
		return
	}
	b.decisionKey = string(key)
	b.changes().Changed()
}

// Changes gives a channel closed at the next change of the decision in force.
func (b *Blocker) Changes() <-chan struct{} {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.changes().Next()
}

// changes returns the feed; the caller holds b.mu.
func (b *Blocker) changes() *changes.Feed {
	if b.decisionFeed == nil {
		b.decisionFeed = changes.New()
	}
	return b.decisionFeed
}

// lockScreen locks the screen when the decision asks for it (bedtime) and
// someone is using the computer: recent input on an unlocked screen. Nothing
// is hidden or closed, so agents keep running. It reports whether the
// decision asks for a locked screen, when apps are left alone.
func (b *Blocker) lockScreen(ctx context.Context, host Host, platform desktop.Platform, now time.Time) bool {
	b.mu.Lock()
	decision := b.decisionAt(now)
	b.mu.Unlock()
	if decision == nil || !decision.LockScreen {
		return false
	}
	locked, err := platform.ScreenLocked()
	if err != nil || locked {
		return true
	}
	idle, err := platform.IdleTime()
	if err != nil || idle > lockInputWithin || now.Sub(b.lastLock) < lockEvery {
		return true
	}
	b.lastLock = now
	lock := b.Lock
	if lock == nil {
		lock = desktop.LockScreen
	}
	if err := lock(); err != nil {
		b.health.Failed(now, err)
		return true
	}
	key := fmt.Sprintf("lock:%d", now.Unix()/60)
	b.record(ctx, host, key, desktop.Window{App: "screen lock"}, *decision, now)
	return true
}

func (b *Blocker) refresh(ctx context.Context, host Host) {
	if b.Credentials == nil {
		b.health.Failed(time.Now(), errors.New("this computer is not paired; run telemetry-desktop login to receive blocking decisions"))
		return
	}
	body, _, err := b.fetch(ctx, "")
	if err != nil {
		b.health.Failed(time.Now(), err)
		return
	}
	b.apply(ctx, host, body)
	b.refreshTargets(ctx, time.Now())
}

// apply takes a fresh answer into use.
func (b *Blocker) apply(ctx context.Context, host Host, body []byte) {
	if err := b.load(body, time.Now()); err != nil {
		b.health.Failed(time.Now(), err)
		return
	}
	host.Queue.SaveCursor(ctx, blockerCursor, string(body), time.Now())
	b.health.Succeeded(time.Now())
	if b.OnNow != nil {
		b.OnNow(body)
	}
}

// watch keeps one request waiting for the answer to change and applies a
// change as soon as it comes. Errors back off; the minute refresh carries on.
func (b *Blocker) watch(ctx context.Context, host Host) {
	pause := 5 * time.Second
	for ctx.Err() == nil {
		b.mu.Lock()
		known := b.fingerprint
		b.mu.Unlock()
		if known == "" {
			if !sleep(ctx, pause) {
				return
			}
			continue
		}
		body, status, err := b.fetch(ctx, known)
		switch {
		case err != nil:
			if !sleep(ctx, pause) {
				return
			}
			pause = min(2*pause, time.Minute)
		case status == http.StatusOK:
			pause = 5 * time.Second
			b.apply(ctx, host, body)
		default:
			pause = 5 * time.Second
		}
	}
}

func sleep(ctx context.Context, d time.Duration) bool {
	select {
	case <-ctx.Done():
		return false
	case <-time.After(d):
		return true
	}
}

// fetch asks for the current answer; with known set it waits up to 50
// seconds for it to differ and returns 304 with no body when it did not.
func (b *Blocker) fetch(ctx context.Context, known string) ([]byte, int, error) {
	address := strings.TrimRight(b.Credentials.BaseURL, "/") + "/v1/device/now"
	client := b.HTTP
	if known != "" {
		address += "?timeout=50&wait=" + url.QueryEscape(known)
		client = &http.Client{Transport: b.HTTP.Transport, Timeout: 75 * time.Second}
	}
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, address, nil)
	if err != nil {
		return nil, 0, err
	}
	request.Header.Set("Authorization", "Bearer "+b.Credentials.Secret)
	request.Header.Set("X-Telemetry-Device-ID", b.Credentials.DeviceID)
	response, err := client.Do(request)
	if err != nil {
		return nil, 0, err
	}
	defer response.Body.Close()
	body, err := io.ReadAll(io.LimitReader(response.Body, 1<<20))
	if err != nil {
		return nil, 0, err
	}
	if response.StatusCode == http.StatusNotModified && known != "" {
		return nil, response.StatusCode, nil
	}
	if response.StatusCode != http.StatusOK {
		return nil, response.StatusCode, fmt.Errorf("decisions: HTTP %d", response.StatusCode)
	}
	return body, response.StatusCode, nil
}

func (b *Blocker) load(body []byte, fetchedAt time.Time) error {
	var now struct {
		Timeline    []policy.Segment `json:"timeline"`
		Fingerprint string           `json:"fingerprint"`
		Budget      json.RawMessage  `json:"budget"`
		PostsSeen   *postsElsewhere  `json:"posts_seen"`
		GeneratedAt time.Time        `json:"generated_at"`
	}
	if err := json.Unmarshal(body, &now); err != nil {
		return fmt.Errorf("decisions: %w", err)
	}
	if b.DistractionsOnly {
		for i := range now.Timeline {
			now.Timeline[i].Decision.BlockAll = false
		}
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	b.timeline, b.fingerprint, b.raw = now.Timeline, now.Fingerprint, append([]byte{}, body...)
	b.loadBudget(now.Budget)
	b.learnDistractions(now.Timeline)
	if now.PostsSeen != nil {
		b.posts.elsewhere = *now.PostsSeen
	}
	if !fetchedAt.IsZero() {
		b.fetchedAt = fetchedAt
		b.clock.set(now.GeneratedAt)
	}
	return nil
}

func (b *Blocker) enforce(ctx context.Context, host Host, window desktop.Window, now time.Time) {
	b.mu.Lock()
	decision := b.decisionAt(now)
	front := window.App
	if _, browser := extensionBrowsers[window.BundleID]; (browser || otherBrowsers[window.BundleID] != "") && b.lastSite != "" {
		front = b.lastSite
	}
	b.mu.Unlock()
	b.seen.add(now, front)
	if window.BundleID == ownBundleID {
		return
	}
	if decision != nil && b.hideBrowser(ctx, host, window, *decision, now) {
		return
	}
	if decision == nil || !Blocks(*decision, window) {
		b.mu.Lock()
		b.blocking = ""
		b.mu.Unlock()
		return
	}
	// Hidden, not quit: the app keeps its state for after the block.
	desktop.BlockApp(closedTitle(window.App, *decision), decision.Reason, window.PID)
	key := fmt.Sprintf("block:%s:%d", window.App, now.Unix()/60)
	b.mu.Lock()
	b.blocking = window.App
	record := key != b.lastBlock
	b.lastBlock = key
	b.mu.Unlock()
	if record {
		b.record(ctx, host, key, window, *decision, now)
	}
}

func (b *Blocker) record(ctx context.Context, host Host, key string, window desktop.Window, decision policy.Decision, now time.Time) {
	payload, _ := json.Marshal(map[string]any{
		"app": window.App, "bundle_id": window.BundleID, "mode": decision.Mode, "reason": decision.Reason,
		"policy_version": decision.PolicyVersion, "block_screen": desktop.BlockScreenSupported(),
	})
	observation := model.Observation{
		SourceInstanceKey: "telemetry-desktop:" + host.DeviceID + ":policy", SourceKind: "desktop_policy", DeviceID: host.DeviceID,
		SourceRecordKey: key, Kind: "desktop.policy_block", OccurredAt: now.UTC(), CollectedAt: now.UTC(),
		SourceSchemaVersion: "desktop-policy-1", OriginalPayload: payload,
	}
	if observation.Normalize() == nil {
		host.Queue.Enqueue(ctx, observation, now)
	}
}

// alwaysOpenHosts stay reachable during any block: planning the day must
// stay possible while a gate is closed.
func (b *Blocker) alwaysOpen(host string) bool {
	if host == "localhost" || host == "127.0.0.1" || host == "::1" {
		return true
	}
	// Signing in to Google passes through this page, whatever YouTube is.
	if host == "accounts.youtube.com" {
		return true
	}
	if b.Credentials != nil {
		if parsed, err := url.Parse(b.Credentials.BaseURL); err == nil && strings.EqualFold(parsed.Hostname(), host) {
			return true
		}
	}
	return false
}

// SiteDecision answers whether host is blocked now, for the browser
// extension. address is the page's full address when the extension sends it;
// a page among the decision's open addresses stays open. A page that may be
// trimmed stays blocked for older extensions, which cover it, and names the
// trim for current ones. Without a current decision nothing is blocked. An
// open distraction is named, so the extension can show its counter.
func (b *Blocker) SiteDecision(host, address string) awserver.SiteDecision {
	b.mu.Lock()
	decision := b.decisionAt(b.now())
	b.lastSite = host
	b.mu.Unlock()
	result := awserver.SiteDecision{Host: host}
	if decision == nil || b.alwaysOpen(host) {
		return result
	}
	if trim, ok := b.singlePage(*decision, host, address); ok {
		result.Blocked, result.Mode, result.Trim = true, ModeLabel(decision.Mode), trim
		result.Reason = "Only a single post or video opens here, from a link or a search engine."
		if trim == "" {
			result.Instead = VideoInstead(*decision, host, address)
		}
		b.recordSite(host, trim, *decision)
		return result
	}
	if posts, ok := b.sitePosts(*decision, host, address); ok {
		b.mu.Lock()
		left := b.postsLeft(posts)
		b.mu.Unlock()
		return b.postsDecision(*decision, host, address, posts, left)
	}
	if BlocksSite(*decision, host) && !policy.AddressOpen(decision.OpenAddresses, address) {
		result.Blocked, result.Mode, result.Reason = true, ModeLabel(decision.Mode), decision.Reason
		result.Trim = TrimmedPage(*decision, host, address)
		if result.Trim == "" {
			result.Instead = VideoInstead(*decision, host, address)
		}
		b.recordSite(host, result.Trim, *decision)
		return result
	}
	b.mu.Lock()
	distractions := b.distractions
	b.mu.Unlock()
	result.Distraction = domainListed(distractions, host) && !domainListed(decision.AlwaysAllowed.Domains, host) &&
		!policy.AddressOpen(decision.OpenAddresses, address)
	return result
}

func (b *Blocker) recordSite(site, trim string, decision policy.Decision) {
	now := time.Now()
	key := fmt.Sprintf("site:%s:%d", site, now.Unix()/60)
	b.mu.Lock()
	host, seen := b.host, b.lastSites[key]
	if host != nil && !seen {
		if len(b.lastSites) > 100 {
			b.lastSites = map[string]bool{}
		}
		b.lastSites[key] = true
	}
	b.mu.Unlock()
	if host == nil || seen {
		return
	}
	fields := map[string]any{"site": site, "mode": decision.Mode, "reason": decision.Reason, "policy_version": decision.PolicyVersion}
	if trim != "" {
		fields["trim"] = trim
	}
	payload, _ := json.Marshal(fields)
	observation := model.Observation{
		SourceInstanceKey: "telemetry-desktop:" + host.DeviceID + ":policy", SourceKind: "desktop_policy", DeviceID: host.DeviceID,
		SourceRecordKey: key, Kind: "desktop.site_block", OccurredAt: now.UTC(), CollectedAt: now.UTC(),
		SourceSchemaVersion: "desktop-policy-1", OriginalPayload: payload,
	}
	if observation.Normalize() == nil {
		host.Queue.Enqueue(context.Background(), observation, now)
	}
}

// TrimFailed records that the extension closed a trimmed page because it no
// longer looked as the extension knows it, with the page's path and what was
// seen, so the change can be found and the trim fixed (owner 2026-11-28: a
// YouTube video closed while trimmed, and nothing said why). The query
// string is left out; at most one record a minute per site and finding.
func (b *Blocker) TrimFailed(site, address, what string) {
	now := time.Now()
	path := address
	if parsed, err := url.Parse(address); err == nil && parsed.Path != "" {
		path = parsed.Path
	}
	if len(what) > 200 {
		what = what[:200]
	}
	key := fmt.Sprintf("trim-failed:%s:%s:%d", site, what, now.Unix()/60)
	b.mu.Lock()
	host, seen := b.host, b.lastSites[key]
	if host != nil && !seen {
		if len(b.lastSites) > 100 {
			b.lastSites = map[string]bool{}
		}
		b.lastSites[key] = true
	}
	b.mu.Unlock()
	if host == nil || seen {
		return
	}
	payload, _ := json.Marshal(map[string]any{"site": site, "path": path, "what": what})
	observation := model.Observation{
		SourceInstanceKey: "telemetry-desktop:" + host.DeviceID + ":policy", SourceKind: "desktop_policy", DeviceID: host.DeviceID,
		SourceRecordKey: key, Kind: "desktop.trim_failed", OccurredAt: now.UTC(), CollectedAt: now.UTC(),
		SourceSchemaVersion: "desktop-policy-1", OriginalPayload: payload,
	}
	if observation.Normalize() == nil {
		host.Queue.Enqueue(context.Background(), observation, now)
	}
}

// BrowserStatus describes the decision in force for the extension's popup,
// and when distractions are next blocked.
func (b *Blocker) BrowserStatus() awserver.BrowserStatus {
	now := b.now()
	b.mu.Lock()
	defer b.mu.Unlock()
	status := awserver.BrowserStatus{BlockingSites: []string{}}
	if !b.fetchedAt.IsZero() {
		fetched := b.fetchedAt.UTC()
		status.FetchedAt = &fetched
	}
	decision := b.decisionAt(now)
	if decision == nil {
		return status
	}
	status.Connected = true
	status.Mode, status.Reason, status.BlockAll = ModeLabel(decision.Mode), decision.Reason, decision.BlockAll
	status.BlockingSites = append(status.BlockingSites, decision.Blocked.Domains...)
	status.SinglePages, status.HoldMinutes = decision.SinglePages, decision.HoldMinutes
	status.AllowedSites, status.OpenAddresses = decision.AlwaysAllowed.Domains, decision.OpenAddresses
	if decision.Posts != nil {
		status.Posts = &awserver.PostsLeft{PerDay: decision.Posts.PerDay, Left: b.postsLeft(*decision.Posts)}
	}
	for _, segment := range b.timeline {
		if segment.From.After(now) && (segment.Decision.BlockAll || len(segment.Decision.Blocked.Domains) > 0) {
			at := segment.From.UTC()
			status.NextBlockAt, status.NextBlockMode = &at, ModeLabel(segment.Decision.Mode)
			break
		}
	}
	return status
}

// BlocksSite applies a decision to a website: a domain entry covers its
// subdomains, and essentials win.
func BlocksSite(decision policy.Decision, host string) bool {
	if domainListed(decision.AlwaysAllowed.Domains, host) {
		return false
	}
	return decision.BlockAll || domainListed(decision.Blocked.Domains, host)
}

// domainListed reports whether host is one of domains or under one.
func domainListed(domains []string, host string) bool {
	host = strings.TrimPrefix(strings.ToLower(host), "www.")
	for _, domain := range domains {
		domain = strings.TrimPrefix(strings.ToLower(domain), "www.")
		if host == domain || strings.HasSuffix(host, "."+domain) {
			return true
		}
	}
	return false
}

// DecisionAt finds the decision in force at now. A device clock slightly
// behind the server still uses the first segment; anything outside the
// timeline returns nil, which blocks nothing.
func DecisionAt(timeline []policy.Segment, now time.Time) *policy.Decision {
	for i := range timeline {
		if !now.Before(timeline[i].From) && now.Before(timeline[i].To) {
			return &timeline[i].Decision
		}
	}
	if len(timeline) > 0 && now.Before(timeline[0].From) && !now.Before(timeline[0].From.Add(-clockTolerance)) {
		return &timeline[0].Decision
	}
	return nil
}

// decisionAt is DecisionAt, and after the last answer's end, when the server
// has not been reached for days, the last decision for as long as it asks to
// be held. The caller holds b.mu.
func (b *Blocker) decisionAt(now time.Time) *policy.Decision {
	if decision := DecisionAt(b.timeline, now); decision != nil || len(b.timeline) == 0 {
		return decision
	}
	last := &b.timeline[len(b.timeline)-1]
	if !now.Before(last.To) && now.Before(last.To.Add(time.Duration(last.Decision.HoldMinutes)*time.Minute)) {
		return &last.Decision
	}
	return nil
}

// Blocks reports whether decision blocks the focused Mac app. Essentials and
// system apps are never blocked.
func Blocks(decision policy.Decision, window desktop.Window) bool {
	matches := func(names []string) bool {
		for _, name := range names {
			if strings.EqualFold(name, window.App) || (window.BundleID != "" && strings.EqualFold(name, window.BundleID)) {
				return true
			}
		}
		return false
	}
	if macSystemSafe[window.BundleID] || matches(decision.AlwaysAllowed.MacApps) {
		return false
	}
	return decision.BlockAll || matches(decision.Blocked.MacApps)
}

// ModeLabel names a decision mode for the block screen.
func ModeLabel(mode string) string {
	switch mode {
	case policy.ModeWork:
		return "Work time"
	case policy.ModeBreak:
		return "Break"
	case policy.ModePlanGate:
		return "Plan your day"
	case policy.ModeGate:
		return "Not yet"
	case policy.ModeUrgent:
		return "Urgent task"
	case policy.ModeRecovery:
		return "Recovery"
	case policy.ModeEmergency:
		return "Emergency"
	case policy.ModeClosed:
		return "Focus hours"
	case policy.ModeLeisure:
		return "Free time"
	case policy.ModeOutside:
		return "Go outside first"
	case policy.ModeMorning:
		return "Morning"
	case modeDoor:
		return "Door open"
	case modeBudgetUsed:
		return "Distraction time used up"
	}
	return mode
}
