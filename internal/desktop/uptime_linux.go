package desktop

import "golang.org/x/sys/unix"

// Linux stops CLOCK_MONOTONIC while asleep; this one counts on.
const uptimeClock = unix.CLOCK_BOOTTIME
