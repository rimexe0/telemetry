package policy

import (
	"fmt"
	"strings"
	"time"
)

// PostLimit is how many social media posts the owner sees a day, all sites
// and computers together (owner request 2026-12-30: "100 post a day would be
// the daily quota for all social medias i use in total"). While it is on, X
// and Reddit open during closed hours until the day's posts are seen, and
// stop there in distraction times too. Work, breaks, bedtime and every other
// hold close them as before. Zero leaves them to the other rules.
type PostLimit struct {
	PerDay int `json:"per_day"`
	// SinglePages closes X, Reddit and YouTube altogether, whatever their
	// labels, but for one post or video opened from elsewhere, such as a
	// search engine (owner request 2027-01-02: "individual x and reddit posts
	// should open but nothing else. same with youtube"). No feed, search or
	// profile opens, so PerDay then counts nothing.
	SinglePages bool `json:"single_pages,omitempty"`
}

func (l PostLimit) Normalize() error {
	if l.PerDay < 0 || l.PerDay > 1000 {
		return fmt.Errorf("%w: post_limit.per_day must be between 0 and 1000", ErrInvalidConfig)
	}
	return nil
}

// Looser reports whether next lets more through: feeds again after single
// pages only, more posts a day, or no limit at all. Switching off waits like a
// raise, so switching off and on again is no way to a higher limit today.
func (l PostLimit) Looser(next PostLimit) bool {
	if l.SinglePages || next.SinglePages {
		return !next.SinglePages
	}
	return l.PerDay > 0 && (next.PerDay == 0 || next.PerDay > l.PerDay)
}

// PostLimitAt is the post limit in force at an instant.
func (c Config) PostLimitAt(at time.Time) PostLimit {
	return ruleAt(c.Timezone, c.PostLimit, c.PostLimitNext, c.PostLimitNextFrom, at)
}

// WithPostLimit sets the limit as of now; a looser one waits for the next
// day (see NextDay).
func (c Config) WithPostLimit(next PostLimit, now time.Time) Config {
	c.PostLimit, c.PostLimitNext, c.PostLimitNextFrom = withRule(c.Timezone, c.PostLimit, c.PostLimitNext, c.PostLimitNextFrom, next, PostLimit.Looser, now, c.NextDay(now))
	return c
}

// DayPosts is the post limit as a decision carries it: how many, and the day
// they count for, so a device knows when to start counting again.
type DayPosts struct {
	PerDay int    `json:"per_day"`
	Day    string `json:"day"`
}

// postDayStart is when the day's posts start again, in minutes after
// midnight: with the earliest wake, so staying up past midnight brings no
// new ones.
const postDayStart = EarliestWake

// postDay is the local date the posts seen at an instant count for.
func postDay(location *time.Location, at time.Time) string {
	local := at.In(location)
	if local.Hour()*60+local.Minute() < postDayStart {
		local = time.Date(local.Year(), local.Month(), local.Day()-1, 12, 0, 0, 0, location)
	}
	return local.Format("2006-01-02")
}

// withPostLimit adds the day's posts to a decision. The emergency unlock
// stays without a limit.
func withPostLimit(config Config, decision Decision, at time.Time) Decision {
	limit := config.PostLimitAt(at)
	if decision.Mode == ModeEmergency {
		return decision
	}
	if limit.SinglePages {
		decision.SinglePages = true
		return decision
	}
	if limit.PerDay == 0 {
		return decision
	}
	location, err := time.LoadLocation(config.Timezone)
	if err != nil {
		location = time.UTC
	}
	decision.Posts = &DayPosts{PerDay: limit.PerDay, Day: postDay(location, at)}
	return decision
}

// SinglePageSite reports whether single pages only holds for a host.
func SinglePageSite(host string) bool {
	host = strings.ToLower(host)
	// Not every address of YouTube: music.youtube.com and the sign-in page
	// have no feed of videos.
	return PostSite(host) != "" || host == "youtube.com" || host == "www.youtube.com" || host == "m.youtube.com"
}

// PostSite names the social site a host belongs to when its posts count
// towards the limit, or "".
func PostSite(host string) string {
	host = strings.ToLower(host)
	for domain, site := range map[string]string{"x.com": "x.com", "twitter.com": "x.com", "reddit.com": "reddit.com"} {
		if host == domain || strings.HasSuffix(host, "."+domain) {
			return site
		}
	}
	return ""
}
