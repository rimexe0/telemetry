package main

import "testing"

func TestReleaseCheckCommands(t *testing.T) {
	none := func(string) string { return "" }
	if releaseCheck(none) != nil {
		t.Fatal("outside systemd and without a command there is no signal")
	}
	systemd := func(name string) string {
		if name == "INVOCATION_ID" {
			return "x"
		}
		return ""
	}
	if releaseCheck(systemd) == nil {
		t.Fatal("under systemd the update units are started")
	}
}
