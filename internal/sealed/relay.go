package sealed

import (
	"bytes"
	"io"
	"log"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

// Relay is the server's door for sealed requests. It opens each one, checks
// it is fresh and not seen before, and passes it to Next as an ordinary
// request, but only for the paths a device uses. The panel and the owner API
// it calls are reached only with the panel session a paired device traded
// its token for through this relay, so the phone app shows the panel
// without Tailscale (owner 2026-11-26) and nothing opens that a paired
// device could not already reach. MCP, owner tokens and sign-in sessions
// cannot be used through it.
type Relay struct {
	Key  *ServerKey
	Next http.Handler
	// MaxBytes caps a sealed request; Window is how far a request's time
	// may be from the server's.
	MaxBytes int64
	Window   time.Duration
	// PerMinute is how many requests one address may make in a minute.
	PerMinute int
	// Browsers, when set, is where a person who opens the relay's address
	// in a browser is sent: the panel on its private address. Devices only
	// ever POST sealed requests, so a GET is always a person.
	Browsers string
	// Reached, when set, is told the host a device's sealed request came
	// in on: the relay's public address as devices know it.
	Reached func(host string)
	// ReleaseCheck, when set, is called for an unsealed POST to
	// /release-check: the release job's "a new release is out" signal. It
	// carries nothing and only makes the server look for a release now; the
	// update itself still checks the release signature, so it is safe to
	// leave open. It is rate limited like any other request.
	ReleaseCheck func()

	mu      sync.Mutex
	seen    map[string]time.Time
	buckets map[string]*bucket
	now     func() time.Time
}

// Paths a device may reach through the relay. Goals, tasks and the earn
// day accept the paired device's own credential, as the device paths do
// (2026-11-30: the phone's goals and tasks were answered 404 here).
var allowed = []string{"/v1/ingest/batches", "/v1/device/", "/v1/earn/", "/v1/goals", "/v1/goals/", "/v1/tasks", "/v1/tasks/"}

// deviceSessionCookie is the panel session a paired device trades its token
// for at /v1/device/panel-session.
const deviceSessionCookie = "telemetry_device_session"

// Headers passed on from inside the seal; any other is dropped.
var passed = []string{"Authorization", "X-Telemetry-Device-ID", "Content-Type", "Accept"}

type bucket struct {
	tokens float64
	at     time.Time
}

func (r *Relay) clock() time.Time {
	if r.now != nil {
		return r.now()
	}
	return time.Now()
}

func (r *Relay) ServeHTTP(writer http.ResponseWriter, request *http.Request) {
	if r.Browsers != "" && (request.Method == http.MethodGet || request.Method == http.MethodHead) {
		writer.Header().Set("Cache-Control", "no-store")
		writer.Header().Set("Referrer-Policy", "no-referrer")
		http.Redirect(writer, request, r.Browsers, http.StatusFound)
		return
	}
	if request.Method != http.MethodPost || (request.URL.Path != "/" && (request.URL.Path != "/release-check" || r.ReleaseCheck == nil)) {
		http.NotFound(writer, request)
		return
	}
	now := r.clock()
	// The tunnel is the only way in, so its client address is trusted.
	address := request.Header.Get("CF-Connecting-IP")
	if address == "" {
		address = request.RemoteAddr
	}
	if !r.allow(address, now) {
		http.Error(writer, "too many requests", http.StatusTooManyRequests)
		return
	}
	if request.URL.Path == "/release-check" {
		r.ReleaseCheck()
		writer.WriteHeader(http.StatusAccepted)
		return
	}
	message, err := io.ReadAll(http.MaxBytesReader(writer, request.Body, r.MaxBytes))
	if err != nil {
		http.Error(writer, "too large", http.StatusRequestEntityTooLarge)
		return
	}
	opened, err := r.Key.Open(message)
	if err != nil {
		http.Error(writer, "bad request", http.StatusBadRequest)
		return
	}
	head := opened.Head
	at := time.UnixMilli(head.At)
	if at.Before(now.Add(-r.Window)) || at.After(now.Add(r.Window)) || len(head.ID) < 16 {
		http.Error(writer, "stale", http.StatusForbidden)
		return
	}
	if !r.first(head.ID, now) {
		http.Error(writer, "replayed", http.StatusConflict)
		return
	}
	if r.Reached != nil {
		r.Reached(request.Host)
	}
	target, err := url.ParseRequestURI(head.Path)
	if err != nil || target.Host != "" {
		r.answer(writer, opened, AnswerHead{Status: http.StatusNotFound}, nil)
		return
	}
	// The panel's own calls to device paths, such as /v1/device/now, carry
	// the session too.
	session, hasSession := panelSession(head.Headers["Cookie"])
	device := reachable(target.Path)
	if !device && (!hasSession || !panelPath(target.Path)) {
		r.answer(writer, opened, AnswerHead{Status: http.StatusNotFound}, nil)
		return
	}
	inner, err := http.NewRequestWithContext(request.Context(), head.Method, target.RequestURI(), bytes.NewReader(opened.Body))
	if err != nil {
		r.answer(writer, opened, AnswerHead{Status: http.StatusBadRequest}, nil)
		return
	}
	for _, name := range passed {
		if value, ok := head.Headers[name]; ok {
			inner.Header.Set(name, value)
		}
	}
	if hasSession {
		inner.Header.Set("Cookie", session)
	}
	if !device {
		// The panel only with the device's panel session, never an owner token.
		inner.Header.Del("Authorization")
	}
	inner.RemoteAddr = address
	recorder := &recorder{header: http.Header{}, status: http.StatusOK}
	r.Next.ServeHTTP(recorder, inner)
	r.answer(writer, opened, AnswerHead{Status: recorder.status, ContentType: recorder.header.Get("Content-Type")}, recorder.body.Bytes())
}

// pairingPath is starting a pairing or asking how one stands, so a phone
// pairs without Tailscale. Approving stays with the owner's signed-in panel.
func pairingPath(path string) bool {
	const sessions = "/v1/pairing/sessions"
	if path == sessions {
		return true
	}
	id, ok := strings.CutPrefix(path, sessions+"/")
	return ok && id != "" && !strings.Contains(id, "/")
}

// panelPath is the panel's pages and the API under /v1/ it calls. MCP and
// the morning code's scan page are not among them.
func panelPath(path string) bool {
	if strings.Contains(path, "..") {
		return false
	}
	return path == "/panel" || strings.HasPrefix(path, "/panel/") || strings.HasPrefix(path, "/v1/")
}

// panelSession picks the device panel session out of a Cookie header, as
// the one cookie to pass on.
func panelSession(header string) (string, bool) {
	for _, part := range strings.Split(header, ";") {
		name, value, ok := strings.Cut(strings.TrimSpace(part), "=")
		if ok && name == deviceSessionCookie && value != "" {
			return name + "=" + value, true
		}
	}
	return "", false
}

func reachable(path string) bool {
	if strings.Contains(path, "..") {
		return false
	}
	if pairingPath(path) {
		return true
	}
	for _, prefix := range allowed {
		if path == prefix || (strings.HasSuffix(prefix, "/") && strings.HasPrefix(path, prefix)) {
			return true
		}
	}
	return false
}

// answer is always 200 on the outside: the real status is inside the seal.
func (r *Relay) answer(writer http.ResponseWriter, opened *Opened, head AnswerHead, body []byte) {
	sealed, err := opened.Answer(head, body)
	if err != nil {
		log.Printf("sealed relay: %v", err)
		http.Error(writer, "internal error", http.StatusInternalServerError)
		return
	}
	writer.Header().Set("Content-Type", "application/octet-stream")
	writer.Header().Set("Cache-Control", "no-store")
	writer.Write(sealed)
}

// first records a request id and reports whether it is new. Ids are kept
// for twice the window, longer than a request's time can be accepted.
func (r *Relay) first(id string, now time.Time) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.seen == nil {
		r.seen = map[string]time.Time{}
	}
	for key, at := range r.seen {
		if now.Sub(at) > 2*r.Window {
			delete(r.seen, key)
		}
	}
	if _, ok := r.seen[id]; ok {
		return false
	}
	r.seen[id] = now
	return true
}

// allow is a token bucket per address: PerMinute requests a minute, with
// up to that many at once.
func (r *Relay) allow(address string, now time.Time) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.buckets == nil {
		r.buckets = map[string]*bucket{}
	}
	limit := float64(r.PerMinute)
	b := r.buckets[address]
	if b == nil {
		if len(r.buckets) > 10000 {
			r.buckets = map[string]*bucket{}
		}
		b = &bucket{tokens: limit, at: now}
		r.buckets[address] = b
	}
	b.tokens = min(limit, b.tokens+now.Sub(b.at).Minutes()*limit)
	b.at = now
	if b.tokens < 1 {
		return false
	}
	b.tokens--
	return true
}

type recorder struct {
	header http.Header
	status int
	wrote  bool
	body   bytes.Buffer
}

func (r *recorder) Header() http.Header { return r.header }

func (r *recorder) WriteHeader(status int) {
	if !r.wrote {
		r.status, r.wrote = status, true
	}
}

func (r *recorder) Write(data []byte) (int, error) {
	r.wrote = true
	return r.body.Write(data)
}
