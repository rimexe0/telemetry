//go:build !darwin && !linux

package desktop

import "time"

func Uptime() (time.Duration, bool) { return 0, false }
