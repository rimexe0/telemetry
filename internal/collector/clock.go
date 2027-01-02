package collector

import (
	"sync"
	"time"

	"github.com/rimexe0/telemetry/internal/desktop"
)

// clockSlack is how far this computer's clock may be from the server's and
// still be the one used.
const clockSlack = 2 * time.Minute

// serverClock tells the time by the server's last answer and how long ago it
// came, counted by the computer's uptime. Setting the computer's clock ahead
// then ends no block (owner request 2027-01-02). Before the first answer after
// a start, and after a restart of the computer, its own clock is used.
type serverClock struct {
	mu     sync.Mutex
	server time.Time
	uptime time.Duration
	// Uptime and Local are replaced in tests.
	Uptime func() (time.Duration, bool)
	Local  func() time.Time
}

func (c *serverClock) local() time.Time {
	if c.Local != nil {
		return c.Local()
	}
	return time.Now()
}

func (c *serverClock) up() (time.Duration, bool) {
	if c.Uptime != nil {
		return c.Uptime()
	}
	return desktop.Uptime()
}

// set takes the time an answer was made at.
func (c *serverClock) set(server time.Time) {
	up, ok := c.up()
	if server.IsZero() || !ok {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	c.server, c.uptime = server, up
}

func (c *serverClock) now() time.Time {
	local := c.local()
	up, ok := c.up()
	c.mu.Lock()
	defer c.mu.Unlock()
	if !ok || c.server.IsZero() || up < c.uptime {
		return local
	}
	now := c.server.Add(up - c.uptime)
	if off := now.Sub(local); off < clockSlack && off > -clockSlack {
		return local
	}
	return now
}

func (b *Blocker) now() time.Time { return b.clock.now() }
