package desktop

import "golang.org/x/sys/unix"

// macOS keeps counting CLOCK_MONOTONIC while asleep.
const uptimeClock = unix.CLOCK_MONOTONIC
