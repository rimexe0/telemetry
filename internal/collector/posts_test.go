package collector

import (
	"context"
	"encoding/json"
	"fmt"
	"path/filepath"
	"testing"
	"time"

	"github.com/rimexe0/telemetry/internal/policy"
	"github.com/rimexe0/telemetry/internal/queue"
)

func postsBlocker(mode string, perDay int, day string) *Blocker {
	decision := policy.Decision{Mode: mode, Reason: "Distractions are closed.", Posts: &policy.DayPosts{PerDay: perDay, Day: day}}
	if mode != policy.ModeLeisure {
		decision.Blocked = policy.Targets{Domains: []string{"x.com", "reddit.com", "tiktok.com"}}
	}
	blocker := &Blocker{Credentials: &Credentials{BaseURL: "https://server.example", DeviceID: "mac"}}
	blocker.timeline = []policy.Segment{{From: time.Now().Add(-time.Minute), To: time.Now().Add(time.Hour), Decision: decision}}
	blocker.distractions = []string{"x.com", "reddit.com", "tiktok.com"}
	return blocker
}

func ids(from, count int) []string {
	list := []string{}
	for i := from; i < from+count; i++ {
		list = append(list, fmt.Sprint(i))
	}
	return list
}

func TestXAndRedditShareTheDaysPosts(t *testing.T) {
	b := postsBlocker(policy.ModeClosed, 100, "2026-12-30")
	if d := b.SiteDecision("x.com", "https://x.com/home"); !d.Blocked || d.Trim != "posts" || d.Posts == nil || d.Posts.Left != 100 {
		t.Fatalf("X opens with the day's posts: %+v", d)
	}
	if r := b.ShowPosts("x.com", ids(1, 60)); len(r.Shown) != 60 || r.Left != 40 || !r.Limited {
		t.Fatalf("got %+v", r)
	}
	// The same posts again, as after a reload or in another tab, cost nothing.
	if r := b.ShowPosts("www.x.com", ids(1, 60)); len(r.Shown) != 60 || r.Left != 40 {
		t.Fatalf("seen posts count again: %+v", r)
	}
	// The same number on the other site is another post.
	if r := b.ShowPosts("www.reddit.com", ids(1, 50)); len(r.Shown) != 40 || r.Left != 0 {
		t.Fatalf("Reddit takes from the same 100: %+v", r)
	}
	for _, page := range [][2]string{{"x.com", "https://x.com/home"}, {"x.com", "https://x.com/search?q=a"}, {"www.reddit.com", "https://www.reddit.com/r/art/"}} {
		if d := b.SiteDecision(page[0], page[1]); !d.Blocked || d.Posts == nil || d.Posts.Left != 0 {
			t.Errorf("%s after the last post: %+v", page[1], d)
		}
	}
	if r := b.ShowPosts("x.com", []string{"1", "9999"}); len(r.Shown) != 1 || r.Shown[0] != "1" {
		t.Errorf("after the last post only seen ones show: %+v", r)
	}
	if status := b.BrowserStatus(); status.Posts == nil || status.Posts.Left != 0 || status.Posts.PerDay != 100 {
		t.Errorf("popup: %+v", status.Posts)
	}
}

func TestTheDaysPostsOpenNothingElse(t *testing.T) {
	const day = "2026-12-30"
	for _, mode := range []string{policy.ModeWork, policy.ModeBreak, policy.ModeBedtime, policy.ModeGate, policy.ModeMorning, policy.ModeOutside, policy.ModeBudgetUsed, policy.ModeRecovery} {
		b := postsBlocker(mode, 100, day)
		if d := b.SiteDecision("x.com", "https://x.com/home"); !d.Blocked || d.Trim != "" || d.Posts != nil {
			t.Errorf("%s must keep X closed: %+v", mode, d)
		}
		if r := b.ShowPosts("x.com", ids(1, 5)); len(r.Shown) != 0 {
			t.Errorf("%s shows posts: %+v", mode, r)
		}
	}
	b := postsBlocker(policy.ModeClosed, 100, day)
	if d := b.SiteDecision("www.tiktok.com", "https://www.tiktok.com/"); !d.Blocked || d.Trim != "" {
		t.Errorf("other distractions stay closed: %+v", d)
	}
	b.timeline[0].Decision.BlockAll = true
	if d := b.SiteDecision("x.com", "https://x.com/home"); !d.Blocked || d.Trim != "" {
		t.Errorf("a full lock keeps X closed: %+v", d)
	}
	// A single Reddit post stays open without its feeds, posts left or not.
	b = postsBlocker(policy.ModeClosed, 1, day)
	b.ShowPosts("reddit.com", ids(1, 1))
	if d := b.SiteDecision("www.reddit.com", "https://www.reddit.com/r/learnart/comments/1abc/x/"); !d.Blocked || d.Trim != "reddit" {
		t.Errorf("single Reddit post: %+v", d)
	}
}

func TestTheDaysPostsHoldInFreeTimeButNotForAnOpening(t *testing.T) {
	b := postsBlocker(policy.ModeLeisure, 2, "2026-12-30")
	if d := b.SiteDecision("x.com", "https://x.com/home"); d.Trim != "posts" {
		t.Fatalf("free time is counted too: %+v", d)
	}
	b.ShowPosts("x.com", ids(1, 2))
	if d := b.SiteDecision("x.com", "https://x.com/home"); !d.Blocked || d.Posts.Left != 0 {
		t.Errorf("free time ends with the posts: %+v", d)
	}
	// Something the owner opened on purpose is not taken back.
	b = postsBlocker(policy.ModeClosed, 2, "2026-12-30")
	b.timeline[0].Decision.Blocked.Domains = []string{"reddit.com", "tiktok.com"}
	if d := b.SiteDecision("x.com", "https://x.com/messages"); d.Blocked {
		t.Errorf("an opening for X is closed by the limit: %+v", d)
	}
	if r := b.ShowPosts("x.com", ids(1, 9)); r.Limited || len(r.Shown) != 9 {
		t.Errorf("an opening counts posts: %+v", r)
	}
	// Without a limit everything is as before.
	b = postsBlocker(policy.ModeClosed, 0, "")
	b.timeline[0].Decision.Posts = nil
	if d := b.SiteDecision("x.com", "https://x.com/home"); !d.Blocked || d.Trim != "" || d.Mode != "Focus hours" {
		t.Errorf("no limit: %+v", d)
	}
}

func TestOtherComputersPostsCountAndANewDayStartsAgain(t *testing.T) {
	b := postsBlocker(policy.ModeClosed, 100, "2026-12-30")
	body, _ := json.Marshal(map[string]any{"timeline": b.timeline, "posts_seen": map[string]any{"day": "2026-12-30", "devices": map[string]int{"mac": 30, "catchy": 90}}})
	if err := b.load(body, time.Now()); err != nil {
		t.Fatal(err)
	}
	// Its own 30 are not taken twice: here they are counted by the IDs.
	if r := b.ShowPosts("x.com", ids(1, 20)); len(r.Shown) != 10 || r.Left != 0 {
		t.Fatalf("got %+v", r)
	}
	b.timeline[0].Decision.Posts = &policy.DayPosts{PerDay: 100, Day: "2026-12-31"}
	if d := b.SiteDecision("x.com", "https://x.com/home"); d.Posts == nil || d.Posts.Left != 100 {
		t.Fatalf("the next day starts full: %+v", d.Posts)
	}
	if r := b.ShowPosts("x.com", ids(1, 20)); r.Left != 80 {
		t.Fatalf("yesterday's posts count again on a new day: %+v", r)
	}
}

func TestTheCountSurvivesARestartAndReachesTheServerOnceADay(t *testing.T) {
	q, err := queue.Open(filepath.Join(t.TempDir(), "q.sqlite3"))
	if err != nil {
		t.Fatal(err)
	}
	defer q.Close()
	ctx, host := context.Background(), Host{Queue: q, DeviceID: "mac"}
	b := postsBlocker(policy.ModeClosed, 100, "2026-12-30")
	b.host = &host
	b.ShowPosts("x.com", ids(1, 70))
	b.sendPosts(ctx, host, time.Now())
	b.sendPosts(ctx, host, time.Now())

	restarted := postsBlocker(policy.ModeClosed, 100, "2026-12-30")
	restarted.host = &host
	restarted.loadPosts(ctx, host)
	if r := restarted.ShowPosts("x.com", ids(1, 200)); len(r.Shown) != 100 || r.Left != 0 {
		t.Fatalf("after a restart: %d shown, %d left", len(r.Shown), r.Left)
	}
	items, err := q.Claim(ctx, 100, time.Minute, time.Now().Add(time.Second))
	if err != nil {
		t.Fatal(err)
	}
	counts := []int{}
	for _, item := range items {
		var payload struct{ Posts int }
		if item.Observation.Kind != "desktop.posts_seen" {
			continue
		}
		if item.Observation.SourceRecordKey != "posts:2026-12-30" || json.Unmarshal(item.Observation.OriginalPayload, &payload) != nil {
			t.Fatalf("got %+v", item.Observation)
		}
		counts = append(counts, payload.Posts)
	}
	if fmt.Sprint(counts) != "[70 100]" {
		t.Errorf("sent %v, want 70 and then 100", counts)
	}
}
