package collector

import (
	"net/url"
	"regexp"
	"strings"

	"github.com/rimexe0/telemetry/internal/policy"
)

// Trimmed pages (owner decision 2026-11-14): while YouTube or Reddit is
// closed by work, focus hours or an urgent task, a few of their pages stay
// usable with the feeds taken out instead of being covered. The extension
// hides the feeds; every other page of the site stays covered. Bedtime, the
// morning and plan-your-day locks, go-outside and recovery keep the whole
// site covered.
var trimModes = map[string]bool{policy.ModeWork: true, policy.ModeBreak: true, policy.ModeClosed: true, policy.ModeUrgent: true}

// youtubeVideo matches one video in a format the trim does not allow: a Short,
// whose page scrolls on into the Shorts feed, or /watch/<id>.
var youtubeVideo = regexp.MustCompile(`^/(shorts|watch)/([A-Za-z0-9_-]{6,})/?$`)

// redditPost matches a single post page.
var redditPost = regexp.MustCompile(`^/((r|u|user)/[^/]+/)?comments/[^/]+`)

// TrimmedPage names the trim the extension applies to address, a page of a
// blocked site, or "" when the page stays covered.
func TrimmedPage(decision policy.Decision, host, address string) string {
	if decision.BlockAll || !trimModes[decision.Mode] {
		return ""
	}
	return pageTrim(host, address, decision.SinglePages)
}

// xPost matches a single X post, with one of its pictures or its video open.
var xPost = regexp.MustCompile(`^/(i/web|i|[A-Za-z0-9_]{1,20})/status/[0-9]+(/(photo|video)/[0-9]+)?/?$`)

// pageTrim is the trim that fits a page, whatever the decision. With single
// pages only, a page that lists posts or videos has none, a search included.
func pageTrim(host, address string, single bool) string {
	parsed, err := url.Parse(address)
	if err != nil || !strings.EqualFold(parsed.Hostname(), host) {
		return ""
	}
	path := parsed.EscapedPath()
	switch strings.TrimPrefix(strings.ToLower(host), "www.") {
	case "youtube.com":
		// The home page shows only the search bar; search results and
		// videos show without suggestions (owner 2027-01-02: keep the
		// trimmed search bar and results open under single_pages too).
		if path == "" || path == "/" || path == "/results" || path == "/watch" || path == "/playlist" || strings.HasPrefix(path, "/live/") {
			return "youtube"
		}
	case "reddit.com":
		if redditPost.MatchString(path) {
			return "reddit"
		}
	case "x.com", "twitter.com":
		// Only the post itself shows, without the replies and suggestions.
		if single && xPost.MatchString(path) {
			return "x"
		}
	}
	return ""
}

// singlePage reports whether single pages only decides about a page, and the
// trim a single post or video shows with; any other page of the site has
// none and stays covered. Something opened on purpose, by an opening or a
// door, is left alone; so is what the owner keeps open.
func (b *Blocker) singlePage(decision policy.Decision, host, address string) (trim string, decides bool) {
	if !decision.SinglePages || !policy.SinglePageSite(host) || domainListed(decision.AlwaysAllowed.Domains, host) || policy.AddressOpen(decision.OpenAddresses, address) {
		return "", false
	}
	if BlocksSite(decision, host) {
		// Bedtime and the other locks close the whole site, for their own reason.
		if decision.BlockAll || !trimModes[decision.Mode] {
			return "", false
		}
		return pageTrim(host, address, true), true
	}
	b.mu.Lock()
	opened := decision.Mode != policy.ModeLeisure && domainListed(b.distractions, host)
	b.mu.Unlock()
	if opened {
		return "", false
	}
	return pageTrim(host, address, true), true
}

// VideoInstead is the address of the same video on the trimmed video page,
// for a covered YouTube page that shows one video in another format, or ""
// otherwise. The cover offers it as a link; the tab's address is never
// changed for the owner (owner request 2026-11-22: a tutorial posted as a
// Short could not be watched).
func VideoInstead(decision policy.Decision, host, address string) string {
	if strings.TrimPrefix(strings.ToLower(host), "www.") != "youtube.com" {
		return ""
	}
	parsed, err := url.Parse(address)
	if err != nil || !strings.EqualFold(parsed.Hostname(), host) {
		return ""
	}
	match := youtubeVideo.FindStringSubmatch(parsed.EscapedPath())
	if match == nil {
		return ""
	}
	instead := "https://" + parsed.Host + "/watch?v=" + match[2]
	if TrimmedPage(decision, host, instead) == "" {
		return ""
	}
	return instead
}
