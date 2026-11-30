package main

import (
	"context"
	"log"
	"os/exec"
	"strings"
	"sync"
	"time"
)

// releaseCheckGap is the least time between two release checks a signal
// starts.
const releaseCheckGap = 30 * time.Second

// releaseCheck is what a paired device's "update now" asks for (owner
// 2026-11-30: when the owner installs an update on a device, the server gets
// it first instead of at its next ten-minute check). TELEMETRY_RELEASE_CHECK_COMMAND names the commands, one
// per line; under systemd the default starts this machine's update units.
// The updater checks the release signature itself, so the signal can't
// install anything that isn't a signed release.
func releaseCheck(getenv func(string) string) func() {
	commands := [][]string{}
	if configured := strings.TrimSpace(getenv("TELEMETRY_RELEASE_CHECK_COMMAND")); configured != "" {
		for _, line := range strings.Split(configured, "\n") {
			if fields := strings.Fields(line); len(fields) > 0 {
				commands = append(commands, fields)
			}
		}
	} else if getenv("INVOCATION_ID") != "" {
		for _, unit := range []string{"telemetry-update@server.service", "telemetry-update@collector.service"} {
			commands = append(commands, []string{"systemctl", "--user", "start", "--no-block", unit})
		}
	}
	if len(commands) == 0 {
		return nil
	}
	var mu sync.Mutex
	var last time.Time
	return func() {
		mu.Lock()
		if time.Since(last) < releaseCheckGap {
			mu.Unlock()
			return
		}
		last = time.Now()
		mu.Unlock()
		go func() {
			for _, command := range commands {
				ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
				output, err := exec.CommandContext(ctx, command[0], command[1:]...).CombinedOutput()
				cancel()
				if err != nil {
					log.Printf("release check: %s: %v %s", strings.Join(command, " "), err, strings.TrimSpace(string(output)))
				}
			}
			log.Printf("release check: started")
		}()
	}
}
