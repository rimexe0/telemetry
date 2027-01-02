//go:build darwin || linux

package desktop

import (
	"time"

	"golang.org/x/sys/unix"
)

// Uptime is how long the computer has been on, asleep included. Unlike the
// clock, nobody can set it.
func Uptime() (time.Duration, bool) {
	var at unix.Timespec
	if err := unix.ClockGettime(uptimeClock, &at); err != nil {
		return 0, false
	}
	return time.Duration(at.Nano()), true
}
