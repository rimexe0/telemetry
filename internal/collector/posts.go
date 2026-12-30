package collector

import (
	"context"
	"encoding/json"
	"fmt"
	"strings"
	"time"

	"github.com/rimexe0/telemetry/internal/awserver"
	"github.com/rimexe0/telemetry/internal/model"
	"github.com/rimexe0/telemetry/internal/policy"
)

// The day's social media posts (owner request 2026-12-30): X and Reddit show
// so many posts a day together and then nothing new. The browser extension
// hides every post until this collector says it may be seen, so a reload,
// another tab or another browser starts no new count. Only post IDs are kept,
// on this computer; the server gets the number.

const postsCursor = "blocker:posts"

// postCount is what was shown on this computer on one post day.
type postCount struct {
	day string
	// ids are the posts shown, as "x.com:123"; one seen again is not counted
	// again.
	ids map[string]bool
	// elsewhere is what the owner's other computers showed.
	elsewhere postsElsewhere
	// sent is the count last queued for the server.
	sent int
}

// postsElsewhere is /v1/device/now's posts_seen: the count of each computer,
// this one included.
type postsElsewhere struct {
	Day     string         `json:"day"`
	Devices map[string]int `json:"devices"`
}

// startDay begins a new count when the decision names another day; the
// caller holds b.mu.
func (b *Blocker) startDay(day string) {
	if b.posts.day != day || b.posts.ids == nil {
		b.posts.day, b.posts.ids, b.posts.sent = day, map[string]bool{}, 0
	}
}

// postsLeft is how many of the day's posts are left, the other computers'
// taken off; the caller holds b.mu.
func (b *Blocker) postsLeft(posts policy.DayPosts) int {
	used := 0
	if b.posts.day == posts.Day {
		used = len(b.posts.ids)
	}
	if b.posts.elsewhere.Day == posts.Day {
		for device, count := range b.posts.elsewhere.Devices {
			if b.Credentials == nil || device != b.Credentials.DeviceID {
				used += count
			}
		}
	}
	return max(0, posts.PerDay-used)
}

// sitePosts reports whether the day's posts decide about a page, and which
// limit holds. It opens a social site only in ordinary closed hours: work,
// breaks, bedtime and every other hold keep it closed. A site that something
// opened on purpose, such as an opening the owner asked for, is left alone.
func (b *Blocker) sitePosts(decision policy.Decision, host, address string) (policy.DayPosts, bool) {
	if decision.Posts == nil || policy.PostSite(host) == "" || domainListed(decision.AlwaysAllowed.Domains, host) || policy.AddressOpen(decision.OpenAddresses, address) {
		return policy.DayPosts{}, false
	}
	free := decision.Mode == policy.ModeLeisure || decision.Mode == policy.ModeDoor
	if BlocksSite(decision, host) {
		return *decision.Posts, decision.Mode == policy.ModeClosed && !decision.BlockAll
	}
	b.mu.Lock()
	distractions := b.distractions
	b.mu.Unlock()
	return *decision.Posts, free || !domainListed(distractions, host)
}

// postsDecision answers for a page the day's posts decide about. It says
// blocked, so an extension that does not know the limit covers the page. A
// single Reddit post stays open without its feeds, as in closed hours
// before, and once the posts are seen too.
func (b *Blocker) postsDecision(decision policy.Decision, host, address string, posts policy.DayPosts, left int) awserver.SiteDecision {
	result := awserver.SiteDecision{Host: host, Blocked: true, Mode: ModeLabel(decision.Mode), Reason: decision.Reason}
	if result.Trim = pageTrim(host, address); result.Trim != "" {
		return result
	}
	result.Trim, result.Posts = "posts", &awserver.PostsLeft{PerDay: posts.PerDay, Left: left}
	result.Mode, result.Reason = "Posts for today", fmt.Sprintf("You have seen today's %d posts. New ones come tomorrow morning.", posts.PerDay)
	if left == 0 {
		b.recordSite(host, "", decision)
	}
	return result
}

// ShowPosts says which of the posts a page is about to show it may, and
// counts the new ones.
func (b *Blocker) ShowPosts(host string, ids []string) awserver.PostsShown {
	b.mu.Lock()
	decision := DecisionAt(b.timeline, time.Now())
	b.mu.Unlock()
	reply := awserver.PostsShown{Shown: []string{}}
	site := policy.PostSite(host)
	if decision == nil || decision.Posts == nil || site == "" {
		reply.Shown = append(reply.Shown, ids...)
		return reply
	}
	posts, open := b.sitePosts(*decision, host, "")
	if !open && !BlocksSite(*decision, host) {
		reply.Shown = append(reply.Shown, ids...)
		return reply
	}
	reply.Limited, reply.PerDay = true, posts.PerDay
	b.mu.Lock()
	b.startDay(posts.Day)
	left, before := b.postsLeft(posts), len(b.posts.ids)
	for _, id := range ids {
		key := site + ":" + id
		if id == "" || len(id) > 64 {
			continue
		}
		if !b.posts.ids[key] {
			if left == 0 || !open {
				continue
			}
			b.posts.ids[key] = true
			left--
		}
		reply.Shown = append(reply.Shown, id)
	}
	reply.Left = left
	host2, changed := b.host, len(b.posts.ids) != before
	b.mu.Unlock()
	if changed && host2 != nil {
		b.savePosts(context.Background(), *host2)
		if left == 0 {
			// The other computers hear of the end without waiting a minute.
			b.sendPosts(context.Background(), *host2, time.Now())
		}
	}
	return reply
}

type savedPosts struct {
	Day  string   `json:"day"`
	IDs  []string `json:"ids"`
	Sent int      `json:"sent"`
}

// savePosts keeps the count across restarts of the collector.
func (b *Blocker) savePosts(ctx context.Context, host Host) {
	b.mu.Lock()
	saved := savedPosts{Day: b.posts.day, IDs: make([]string, 0, len(b.posts.ids)), Sent: b.posts.sent}
	for id := range b.posts.ids {
		saved.IDs = append(saved.IDs, id)
	}
	b.mu.Unlock()
	raw, _ := json.Marshal(saved)
	if err := host.Queue.SaveCursor(ctx, postsCursor, string(raw), time.Now()); err != nil {
		b.health.Failed(time.Now(), err)
	}
}

func (b *Blocker) loadPosts(ctx context.Context, host Host) {
	raw, ok, err := host.Queue.LoadCursor(ctx, postsCursor)
	var saved savedPosts
	if err != nil || !ok || json.Unmarshal([]byte(raw), &saved) != nil {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	b.posts.day, b.posts.sent, b.posts.ids = saved.Day, saved.Sent, map[string]bool{}
	for _, id := range saved.IDs {
		b.posts.ids[id] = true
	}
}

// sendPosts queues the day's count for the server when it changed: one
// record a day, revised as the count grows.
func (b *Blocker) sendPosts(ctx context.Context, host Host, now time.Time) {
	b.mu.Lock()
	day, count, sites := b.posts.day, len(b.posts.ids), map[string]int{}
	for id := range b.posts.ids {
		site, _, _ := strings.Cut(id, ":")
		sites[site]++
	}
	unchanged := count == b.posts.sent
	b.mu.Unlock()
	occurred, err := time.Parse("2006-01-02", day)
	if unchanged || err != nil {
		return
	}
	payload, _ := json.Marshal(map[string]any{"day": day, "posts": count, "sites": sites})
	observation := model.Observation{
		SourceInstanceKey: "telemetry-desktop:" + host.DeviceID + ":posts", SourceKind: "desktop_posts", DeviceID: host.DeviceID,
		SourceRecordKey: "posts:" + day, Kind: "desktop.posts_seen", OccurredAt: occurred, CollectedAt: now.UTC(),
		SourceSchemaVersion: "desktop-posts-1", OriginalPayload: payload,
	}
	if observation.Normalize() != nil {
		return
	}
	if _, err := host.Queue.Enqueue(ctx, observation, now); err != nil {
		b.health.Failed(now, err)
		return
	}
	b.mu.Lock()
	if b.posts.day == day {
		b.posts.sent = count
	}
	b.mu.Unlock()
	b.savePosts(ctx, host)
}
