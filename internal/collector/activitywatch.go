package collector

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"time"

	"github.com/rimexe0/telemetry/internal/awserver"
)

// ActivityWatchAPI serves the ActivityWatch REST subset used by the
// ActivityWatch browser extension and aw-watcher-codex, on loopback only.
type ActivityWatchAPI struct {
	Listen  string
	Version string
	// Site answers the browser extension's site checks when the blocker runs.
	Site    func(host, address string) awserver.SiteDecision
	Browser func() awserver.BrowserStatus
	// TrimFailed hears that a trimmed page was closed, and what was seen.
	TrimFailed func(host, address, what string)
	// ShowPosts answers which social media posts a page may show.
	ShowPosts func(host string, ids []string) awserver.PostsShown
	// CheckIn hears the extension's requests when the blocker runs.
	CheckIn func(remote string, incognito *bool)
	// Tabs hears the titles of the tabs each copy of the extension shows.
	Tabs func(remote string, titles []string)
	// Changes tells the extension when the decision in force changes.
	Changes func() <-chan struct{}
	// ExtensionVersion names the extension version kept for browsers to load.
	ExtensionVersion func() string
	// ExtensionPackage names the packed extension browser policy installs.
	ExtensionPackage func() string
	// FirefoxPackage names the package Firefox-family browser policy installs.
	FirefoxPackage func() string
	// Budget and Device serve the extension's door screen and counter.
	Budget func() any
	Device func(ctx context.Context, path string, body []byte) (int, []byte)
	// Now, Earn, Prompt, AnswerPrompt and Backdate serve the menu bar app.
	Now          func() ([]byte, time.Time)
	Earn         func(ctx context.Context, method, path string, body []byte) (int, []byte)
	Prompt       func() any
	AnswerPrompt func(id int64, choice int) bool
	Backdate     func() any
	// Extensions serves the app's browser extension setup step.
	Extensions func() any
}

func (*ActivityWatchAPI) Name() string { return "activitywatch-api" }

func (a *ActivityWatchAPI) Run(ctx context.Context, host Host) error {
	address, _, err := net.SplitHostPort(a.Listen)
	if err != nil {
		return err
	}
	if ip := net.ParseIP(address); ip == nil || !ip.IsLoopback() {
		return errors.New("the ActivityWatch API must listen on a loopback address")
	}
	listener, err := net.Listen("tcp", a.Listen)
	if err != nil {
		return fmt.Errorf("listen %s (is aw-server still running?): %w", a.Listen, err)
	}
	server := &http.Server{
		Handler: awserver.Handler{Store: host.Store, Hostname: host.Hostname, Version: a.Version, Site: a.Site, TrimFailed: a.TrimFailed, ShowPosts: a.ShowPosts, Status: a.Browser, CheckIn: a.CheckIn, Tabs: a.Tabs, Changes: a.Changes, ExtensionVersion: a.ExtensionVersion, ExtensionPackage: a.ExtensionPackage,
			FirefoxPackage: a.FirefoxPackage, Budget: a.Budget, Device: a.Device,
			Now: a.Now, Earn: a.Earn, Prompt: a.Prompt, AnswerPrompt: a.AnswerPrompt, Backdate: a.Backdate, Extensions: a.Extensions},
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
	}
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		server.Shutdown(shutdown)
	}()
	if err := server.Serve(listener); !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	return nil
}

func (a *ActivityWatchAPI) Status() map[string]any { return map[string]any{"listen": a.Listen} }
