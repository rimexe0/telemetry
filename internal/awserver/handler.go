package awserver

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"html"
	"io"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/coder/websocket"
)

const maxBody = 1 << 20

// Handler serves the part of the ActivityWatch REST API that its browser
// extension and aw-watcher-codex use. It must only listen on loopback.
type Handler struct {
	Store    *Store
	Hostname string
	Version  string
	// Site, when set, answers whether a website is blocked right now, for
	// the Telemetry browser extension. address is the page's full address
	// when the extension sends it.
	Site func(host, address string) SiteDecision
	// TrimFailed, when set, hears that a trimmed page stopped looking as the
	// extension knows it and was closed: the page's address and what was
	// seen, such as a feed's selector showing.
	TrimFailed func(host, address, what string)
	// ShowPosts, when set, hears which social media posts a page is about to
	// show and answers which of them it may, while the owner has a limit of
	// posts a day.
	ShowPosts func(host string, ids []string) PostsShown
	// Status, when set, describes the decision in force for the extension.
	Status func() BrowserStatus
	// CheckIn, when set, hears each request from the Telemetry extension:
	// the connection's remote address, and whether the extension may run in
	// private windows when it said so.
	CheckIn func(remote string, incognito *bool)
	// Tabs, when set, hears the titles of the tabs one copy of the extension
	// shows: each browser profile runs its own copy.
	Tabs func(remote string, titles []string)
	// Changes, when set, gives a channel closed at the next change of the
	// decision in force; the extension hears of it through /api/telemetry/events.
	Changes func() <-chan struct{}
	// ExtensionVersion, when set, names the extension version kept for this
	// browser to load, so an older one can reload itself.
	ExtensionVersion func() string
	// ExtensionPackage, when set, names the packed extension kept beside it,
	// which browser policy installs from here on Linux.
	ExtensionPackage func() string
	// FirefoxPackage, when set, names the extension packed for Firefox and
	// LibreWolf, which their browser policy installs and updates from here.
	FirefoxPackage func() string
	// Budget, when set, describes the distraction budget for the
	// extension's door screen and counter.
	Budget func() any
	// Device, when set, makes one of the extension's budget calls (the
	// door, Back, cancelling a waiting door, habit ticks) to the server
	// with this computer's credentials, which the extension never holds. It
	// returns the server's status and JSON body.
	Device func(ctx context.Context, path string, body []byte) (int, []byte)
	// Now, when set, returns the last decision answer as the server sent
	// it and when it was fetched, for the menu bar app, which follows its
	// timeline offline.
	Now func() ([]byte, time.Time)
	// Earn, when set, makes one of the menu bar app's task and session
	// calls (path is after /v1/) with this computer's credentials.
	Earn func(ctx context.Context, method, path string, body []byte) (int, []byte)
	// Prompt and AnswerPrompt, when set, hand the collector's notices to
	// the menu bar app and take back the button pressed.
	Prompt       func() any
	AnswerPrompt func(id int64, choice int) bool
	// Backdate, when set, offers an earlier start of the running session.
	Backdate func() any
	// Extensions, when set, tells the app which browsers' extensions
	// checked in and where the unpacked extension is kept, for its
	// browser extension setup step.
	Extensions func() any
}

// ExtensionID is the packed Telemetry extension's ID, fixed by the key the
// release signs it with.
const ExtensionID = "fachbjhigbkfbbplbnoephgnkgghhbfa"

// BrowserStatus is what the extension shows in its popup.
type BrowserStatus struct {
	Connected     bool       `json:"connected"`
	Mode          string     `json:"mode,omitempty"`
	Reason        string     `json:"reason,omitempty"`
	BlockingSites []string   `json:"blocking_sites"`
	BlockAll      bool       `json:"block_all"`
	NextBlockAt   *time.Time `json:"next_block_at,omitempty"`
	NextBlockMode string     `json:"next_block_mode,omitempty"`
	Posts         *PostsLeft `json:"posts,omitempty"`
	FetchedAt     *time.Time `json:"decisions_fetched_at,omitempty"`
	// What the extension needs to keep sites closed by itself for HoldMinutes
	// after this collector stops answering: whether only single posts and
	// videos open, and what stays open meanwhile.
	SinglePages   bool     `json:"single_pages,omitempty"`
	HoldMinutes   int      `json:"hold_minutes,omitempty"`
	AllowedSites  []string `json:"allowed_sites,omitempty"`
	OpenAddresses []string `json:"open_addresses,omitempty"`
}

// SiteDecision is what the browser extension needs to block a site.
type SiteDecision struct {
	Host    string `json:"host"`
	Blocked bool   `json:"blocked"`
	Mode    string `json:"mode,omitempty"`
	Reason  string `json:"reason,omitempty"`
	// Trim names how the extension may show a blocked page with its feeds
	// hidden instead of covering it, such as "youtube".
	Trim string `json:"trim,omitempty"`
	// Instead is the same video as a page the trim allows, for a covered
	// page that shows one video in a closed format, such as a Short.
	Instead string `json:"instead,omitempty"`
	// Distraction marks an open site that is one of the owner's
	// distractions, where the extension shows its counter.
	Distraction bool `json:"distraction,omitempty"`
	// Posts is what is left of the day's posts, with the trim "posts": the
	// page shows them one by one and hides the rest.
	Posts *PostsLeft `json:"posts,omitempty"`
}

// PostsLeft is the day's social media posts and how many are left of them.
type PostsLeft struct {
	PerDay int `json:"per_day"`
	Left   int `json:"left"`
}

// PostsShown answers which posts a page may show. Limited is false while no
// limit applies, when a page shows everything.
type PostsShown struct {
	Limited bool     `json:"limited"`
	PerDay  int      `json:"per_day"`
	Left    int      `json:"left"`
	Shown   []string `json:"shown"`
}

// maxPostIDs is the most posts one page may ask about at once.
const maxPostIDs = 200

func (h Handler) ServeHTTP(writer http.ResponseWriter, request *http.Request) {
	origin := request.Header.Get("Origin")
	// The app's server calls carry the owner's data and settings: only the
	// app, which sends no Origin, may make them; no web page or extension.
	if origin != "" && (strings.HasPrefix(request.URL.Path, "/api/telemetry/v1/") || request.URL.Path == "/api/telemetry/extensions") {
		writeError(writer, http.StatusForbidden, "origin not allowed")
		return
	}
	if origin != "" {
		// Web pages must not be able to write activity; browser extensions may.
		if !extensionOrigin(origin) {
			writeError(writer, http.StatusForbidden, "origin not allowed")
			return
		}
		writer.Header().Set("Access-Control-Allow-Origin", origin)
		writer.Header().Set("Access-Control-Allow-Methods", "GET, POST, DELETE")
		writer.Header().Set("Access-Control-Allow-Headers", "Content-Type, Authorization")
		if request.Method == http.MethodOptions {
			writer.WriteHeader(http.StatusNoContent)
			return
		}
	}
	// Chromium can leave out the Origin of an extension's request to an
	// address it has permission for, so every request to these two counts;
	// the blocker works out from the connection which app made it.
	if request.URL.Path == "/api/telemetry/status" && request.Method == http.MethodGet {
		if h.CheckIn != nil {
			var incognito *bool
			if value := request.URL.Query().Get("incognito"); value != "" {
				allowed := value == "1"
				incognito = &allowed
			}
			h.CheckIn(request.RemoteAddr, incognito)
		}
		status := BrowserStatus{BlockingSites: []string{}}
		if h.Status != nil {
			status = h.Status()
		}
		writeJSON(writer, http.StatusOK, status)
		return
	}
	if request.URL.Path == "/api/telemetry/events" && request.Method == http.MethodGet {
		h.events(writer, request)
		return
	}
	if request.URL.Path == "/api/telemetry/site" && request.Method == http.MethodGet {
		host := strings.ToLower(strings.TrimSpace(request.URL.Query().Get("host")))
		decision := SiteDecision{Host: host}
		if h.CheckIn != nil {
			h.CheckIn(request.RemoteAddr, nil)
		}
		if h.Site != nil && host != "" {
			decision = h.Site(host, request.URL.Query().Get("url"))
		}
		writeJSON(writer, http.StatusOK, decision)
		return
	}
	if request.URL.Path == "/api/telemetry/trim-failed" && request.Method == http.MethodPost {
		var input struct {
			Host string `json:"host"`
			URL  string `json:"url"`
			What string `json:"what"`
		}
		if err := json.NewDecoder(http.MaxBytesReader(writer, request.Body, 4<<10)).Decode(&input); err != nil {
			writeError(writer, http.StatusBadRequest, "body must be {host, url, what}")
			return
		}
		host := strings.ToLower(strings.TrimSpace(input.Host))
		if h.TrimFailed != nil && host != "" {
			h.TrimFailed(host, input.URL, input.What)
		}
		writer.WriteHeader(http.StatusNoContent)
		return
	}
	if request.URL.Path == "/api/telemetry/posts" && request.Method == http.MethodPost && h.ShowPosts != nil {
		var input struct {
			Host string   `json:"host"`
			IDs  []string `json:"ids"`
		}
		if err := json.NewDecoder(http.MaxBytesReader(writer, request.Body, 32<<10)).Decode(&input); err != nil || len(input.IDs) > maxPostIDs {
			writeError(writer, http.StatusBadRequest, "body must be {host, ids}, with at most 200 ids")
			return
		}
		writeJSON(writer, http.StatusOK, h.ShowPosts(strings.ToLower(strings.TrimSpace(input.Host)), input.IDs))
		return
	}
	if request.URL.Path == "/api/telemetry/budget" && request.Method == http.MethodGet && h.Budget != nil {
		writeJSON(writer, http.StatusOK, h.Budget())
		return
	}
	// Only the extension and local programs get here: a web page's request
	// carries its own origin and was refused above.
	if call, ok := strings.CutPrefix(request.URL.Path, "/api/telemetry/device/"); ok && request.Method == http.MethodPost && h.Device != nil {
		body, err := io.ReadAll(http.MaxBytesReader(writer, request.Body, 4<<10))
		if err != nil {
			writeError(writer, http.StatusBadRequest, "request body too large")
			return
		}
		status, reply := h.Device(request.Context(), call, body)
		writer.Header().Set("Content-Type", "application/json")
		writer.WriteHeader(status)
		writer.Write(reply)
		return
	}
	if h.menuBar(writer, request) {
		return
	}
	if request.URL.Path == "/api/telemetry/extension.xml" && request.Method == http.MethodGet && h.ExtensionPackage != nil {
		h.extensionUpdate(writer)
		return
	}
	if request.URL.Path == "/api/telemetry/extension.crx" && request.Method == http.MethodGet && h.ExtensionPackage != nil {
		writer.Header().Set("Content-Type", "application/x-chrome-extension")
		http.ServeFile(writer, request, h.ExtensionPackage())
		return
	}
	if request.URL.Path == "/api/telemetry/updates.json" && request.Method == http.MethodGet && h.FirefoxPackage != nil {
		h.firefoxUpdate(writer)
		return
	}
	if request.URL.Path == "/api/telemetry/extension.xpi" && request.Method == http.MethodGet && h.FirefoxPackage != nil {
		writer.Header().Set("Content-Type", "application/x-xpinstall")
		http.ServeFile(writer, request, h.FirefoxPackage())
		return
	}
	path, ok := strings.CutPrefix(request.URL.EscapedPath(), "/api/0/")
	if !ok {
		writeError(writer, http.StatusNotFound, "not found")
		return
	}
	parts := strings.Split(strings.TrimSuffix(path, "/"), "/")
	switch {
	case len(parts) == 1 && parts[0] == "info" && request.Method == http.MethodGet:
		writeJSON(writer, http.StatusOK, map[string]any{"hostname": h.Hostname, "version": h.Version, "testing": false, "device_id": h.Store.deviceID})
	case len(parts) == 1 && parts[0] == "buckets" && request.Method == http.MethodGet:
		writeJSON(writer, http.StatusOK, h.Store.Buckets())
	case len(parts) >= 2 && parts[0] == "buckets":
		id, err := url.PathUnescape(parts[1])
		if err != nil || id == "" {
			writeError(writer, http.StatusBadRequest, "invalid bucket id")
			return
		}
		h.bucket(writer, request, id, parts[2:])
	default:
		writeError(writer, http.StatusNotFound, "not supported by the Telemetry desktop collector")
	}
}

// events keeps a WebSocket open to the extension: a hello naming the kept
// extension version, then "changed" at every change of the decision in force,
// so open tabs follow it at once instead of at the extension's 30-second
// alarm. Only extensions may connect. What the extension sends keeps its
// service worker alive and counts as a check-in.
func (h Handler) events(writer http.ResponseWriter, request *http.Request) {
	if !extensionOrigin(request.Header.Get("Origin")) {
		writeError(writer, http.StatusForbidden, "origin not allowed")
		return
	}
	if h.Changes == nil {
		writeError(writer, http.StatusNotFound, "the blocker is not running")
		return
	}
	// The origin is checked above; extensions have no host to compare with.
	conn, err := websocket.Accept(writer, request, &websocket.AcceptOptions{InsecureSkipVerify: true})
	if err != nil {
		return
	}
	defer conn.CloseNow()
	ctx, cancel := context.WithCancel(request.Context())
	defer cancel()
	go func() {
		defer cancel()
		for {
			_, data, err := conn.Read(ctx)
			if err != nil {
				return
			}
			var message struct {
				Type   string   `json:"type"`
				Titles []string `json:"titles"`
			}
			if h.Tabs != nil && json.Unmarshal(data, &message) == nil && message.Type == "tabs" {
				h.Tabs(request.RemoteAddr, message.Titles)
			} else if h.CheckIn != nil {
				h.CheckIn(request.RemoteAddr, nil)
			}
		}
	}()
	if h.CheckIn != nil {
		h.CheckIn(request.RemoteAddr, nil)
	}
	send := func(message map[string]any) bool {
		data, _ := json.Marshal(message)
		writeCtx, done := context.WithTimeout(ctx, 5*time.Second)
		defer done()
		return conn.Write(writeCtx, websocket.MessageText, data) == nil
	}
	// Taken before the hello, so a change right after it is not missed.
	next := h.Changes()
	hello := map[string]any{"type": "hello"}
	if h.ExtensionVersion != nil {
		hello["extension_version"] = h.ExtensionVersion()
	}
	if !send(hello) {
		return
	}
	// The kept version can change while the connection is open.
	repeat := time.NewTicker(time.Minute)
	defer repeat.Stop()
	for {
		select {
		case <-ctx.Done():
			conn.Close(websocket.StatusNormalClosure, "")
			return
		case <-repeat.C:
			if h.ExtensionVersion != nil {
				hello["extension_version"] = h.ExtensionVersion()
			}
			if !send(hello) {
				return
			}
		case <-next:
			next = h.Changes()
			if !send(map[string]any{"type": "changed"}) {
				return
			}
		}
	}
}

func (h Handler) bucket(writer http.ResponseWriter, request *http.Request, id string, rest []string) {
	ctx := request.Context()
	switch {
	case len(rest) == 0 && request.Method == http.MethodGet:
		bucket, ok := h.Store.Bucket(id)
		if !ok {
			writeError(writer, http.StatusNotFound, ErrNoBucket.Error())
			return
		}
		writeJSON(writer, http.StatusOK, bucket)
	case len(rest) == 0 && request.Method == http.MethodPost:
		var bucket Bucket
		if !readJSON(writer, request, &bucket) {
			return
		}
		bucket.ID = id
		created, err := h.Store.EnsureBucket(ctx, bucket)
		if err != nil {
			writeError(writer, http.StatusInternalServerError, err.Error())
			return
		}
		if !created {
			// ActivityWatch clients treat 304 as "already exists".
			writer.WriteHeader(http.StatusNotModified)
			return
		}
		writeJSON(writer, http.StatusOK, map[string]any{})
	case len(rest) == 0 && request.Method == http.MethodDelete:
		if err := h.Store.DeleteBucket(ctx, id); errors.Is(err, ErrNoBucket) {
			writeError(writer, http.StatusNotFound, err.Error())
		} else if err != nil {
			writeError(writer, http.StatusInternalServerError, err.Error())
		} else {
			writeJSON(writer, http.StatusOK, map[string]any{})
		}
	case len(rest) == 1 && rest[0] == "heartbeat" && request.Method == http.MethodPost:
		pulsetime, err := strconv.ParseFloat(request.URL.Query().Get("pulsetime"), 64)
		if err != nil {
			writeError(writer, http.StatusBadRequest, "pulsetime is required")
			return
		}
		var heartbeat Event
		if !readJSON(writer, request, &heartbeat) {
			return
		}
		event, err := h.Store.Heartbeat(ctx, id, heartbeat, pulsetime)
		if !writeStoreError(writer, err) {
			writeJSON(writer, http.StatusOK, event)
		}
	case len(rest) == 1 && rest[0] == "events" && request.Method == http.MethodPost:
		var raw json.RawMessage
		if !readJSON(writer, request, &raw) {
			return
		}
		var events []Event
		if strings.HasPrefix(strings.TrimSpace(string(raw)), "[") {
			if err := json.Unmarshal(raw, &events); err != nil {
				writeError(writer, http.StatusBadRequest, "invalid events")
				return
			}
		} else {
			var event Event
			if err := json.Unmarshal(raw, &event); err != nil {
				writeError(writer, http.StatusBadRequest, "invalid event")
				return
			}
			events = []Event{event}
		}
		inserted, err := h.Store.Insert(ctx, id, events)
		if !writeStoreError(writer, err) {
			writeJSON(writer, http.StatusOK, inserted)
		}
	default:
		writeError(writer, http.StatusNotFound, "not supported by the Telemetry desktop collector")
	}
}

func extensionOrigin(origin string) bool {
	for _, prefix := range []string{"chrome-extension://", "moz-extension://", "safari-web-extension://"} {
		if strings.HasPrefix(origin, prefix) {
			return true
		}
	}
	return false
}

func readJSON(writer http.ResponseWriter, request *http.Request, target any) bool {
	body, err := io.ReadAll(http.MaxBytesReader(writer, request.Body, maxBody))
	if err != nil || json.Unmarshal(body, target) != nil {
		writeError(writer, http.StatusBadRequest, "request body must be JSON")
		return false
	}
	return true
}

func writeStoreError(writer http.ResponseWriter, err error) bool {
	switch {
	case err == nil:
		return false
	case errors.Is(err, ErrNoBucket):
		writeError(writer, http.StatusNotFound, err.Error())
	case errors.Is(err, ErrInvalidEvent):
		writeError(writer, http.StatusBadRequest, err.Error())
	default:
		writeError(writer, http.StatusInternalServerError, err.Error())
	}
	return true
}

func writeJSON(writer http.ResponseWriter, status int, value any) {
	writer.Header().Set("Content-Type", "application/json")
	writer.WriteHeader(status)
	_ = json.NewEncoder(writer).Encode(value)
}

func writeError(writer http.ResponseWriter, status int, message string) {
	writeJSON(writer, status, map[string]string{"message": message})
}

// extensionUpdate answers the browser's update check for the packed
// extension, in the update manifest format Chromium reads.
func (h Handler) extensionUpdate(writer http.ResponseWriter) {
	version := ""
	if h.ExtensionVersion != nil {
		version = h.ExtensionVersion()
	}
	if _, err := os.Stat(h.ExtensionPackage()); err != nil || version == "" {
		writeError(writer, http.StatusNotFound, "no packed extension is kept here")
		return
	}
	writer.Header().Set("Content-Type", "text/xml")
	fmt.Fprintf(writer, `<?xml version="1.0" encoding="UTF-8"?>
<gupdate xmlns="http://www.google.com/update2/response" protocol="2.0">
  <app appid="%s">
    <updatecheck codebase="http://127.0.0.1:5600/api/telemetry/extension.crx" version="%s" />
  </app>
</gupdate>
`, ExtensionID, html.EscapeString(version))
}

// menuBar serves the menu bar app's calls and reports whether it did.
func (h Handler) menuBar(writer http.ResponseWriter, request *http.Request) bool {
	path := request.URL.Path
	switch {
	case path == "/api/telemetry/now" && request.Method == http.MethodGet && h.Now != nil:
		body, fetched := h.Now()
		reply := struct {
			FetchedAt *time.Time      `json:"fetched_at"`
			Now       json.RawMessage `json:"now"`
		}{Now: json.RawMessage("null")}
		if len(body) > 0 && json.Valid(body) {
			reply.Now = body
		}
		if !fetched.IsZero() {
			reply.FetchedAt = &fetched
		}
		writeJSON(writer, http.StatusOK, reply)
		return true
	case path == "/api/telemetry/extensions" && request.Method == http.MethodGet && h.Extensions != nil:
		writeJSON(writer, http.StatusOK, h.Extensions())
		return true
	case strings.HasPrefix(path, "/api/telemetry/v1/") && h.Earn != nil:
		call := strings.TrimPrefix(path, "/api/telemetry/v1/")
		if request.URL.RawQuery != "" {
			call += "?" + request.URL.RawQuery
		}
		// The policy the Settings page saves carries every distraction group.
		body, err := io.ReadAll(http.MaxBytesReader(writer, request.Body, 512<<10))
		if err != nil {
			writeError(writer, http.StatusBadRequest, "request body too large")
			return true
		}
		status, reply := h.Earn(request.Context(), request.Method, call, body)
		writer.Header().Set("Content-Type", "application/json")
		writer.WriteHeader(status)
		writer.Write(reply)
		return true
	case path == "/api/telemetry/prompt" && request.Method == http.MethodGet && h.Prompt != nil:
		writeJSON(writer, http.StatusOK, map[string]any{"prompt": h.Prompt()})
		return true
	case strings.HasPrefix(path, "/api/telemetry/prompt/") && request.Method == http.MethodPost && h.AnswerPrompt != nil:
		id, err := strconv.ParseInt(strings.TrimPrefix(path, "/api/telemetry/prompt/"), 10, 64)
		var input struct {
			Choice int `json:"choice"`
		}
		if err != nil || json.NewDecoder(http.MaxBytesReader(writer, request.Body, 1<<10)).Decode(&input) != nil {
			writeError(writer, http.StatusBadRequest, "body must be {choice}")
			return true
		}
		if !h.AnswerPrompt(id, input.Choice) {
			writeError(writer, http.StatusNotFound, "that notice is gone")
			return true
		}
		writer.WriteHeader(http.StatusNoContent)
		return true
	case path == "/api/telemetry/backdate" && request.Method == http.MethodGet && h.Backdate != nil:
		writeJSON(writer, http.StatusOK, map[string]any{"hint": h.Backdate()})
		return true
	}
	return false
}
