package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"testing"
)

func TestGuardAction(t *testing.T) {
	cases := []struct {
		loaded  bool
		printed string
		want    string
	}{
		{false, "", "bootstrap"},
		{true, "\tstate = running\n\tpid = 81855\n", ""},
		// The October and November failures: loaded, but launchd refuses the
		// replaced program.
		{true, "\tstate = spawn scheduled\n\tlast exit code = 78: EX_CONFIG\n\tjob state = spawn failed\n", "reload"},
		// Exited a moment ago; KeepAlive starts it again by itself.
		{true, "\tstate = not running\n\tlast exit code = 1\n", ""},
	}
	for _, c := range cases {
		if got := guardAction(c.loaded, c.printed); got != c.want {
			t.Errorf("guardAction(%v, %q) = %q, want %q", c.loaded, c.printed, got, c.want)
		}
	}
}

func TestRestoreJobPutsBackOnlyAMissingFile(t *testing.T) {
	dir := t.TempDir()
	kept, job := filepath.Join(dir, "kept.plist"), filepath.Join(dir, "job.plist")
	os.WriteFile(kept, []byte("kept"), 0o644)
	if err := restoreJob(kept, job, os.Getuid()); err != nil {
		t.Fatal(err)
	}
	if data, _ := os.ReadFile(job); string(data) != "kept" {
		t.Fatalf("job = %q", data)
	}
	// The owner's own file is never overwritten.
	os.WriteFile(job, []byte("owner's"), 0o644)
	restoreJob(kept, job, os.Getuid())
	if data, _ := os.ReadFile(job); string(data) != "owner's" {
		t.Fatalf("job overwritten: %q", data)
	}
}

func TestRestorePolicyPutsBackAChangedFile(t *testing.T) {
	dir := t.TempDir()
	kept, policy := filepath.Join(dir, "kept.plist"), filepath.Join(dir, "managed.plist")
	os.WriteFile(kept, []byte("forcelist"), 0o644)

	// Missing: written.
	if err := restorePolicy(kept, policy); err != nil {
		t.Fatal(err)
	}
	if data, _ := os.ReadFile(policy); string(data) != "forcelist" {
		t.Fatalf("policy = %q", data)
	}

	// Unchanged: left alone.
	if err := restorePolicy(kept, policy); err != nil {
		t.Fatal(err)
	}

	// Changed: put back.
	os.WriteFile(policy, []byte("no extension"), 0o644)
	if err := restorePolicy(kept, policy); err != nil {
		t.Fatal(err)
	}
	if data, _ := os.ReadFile(policy); string(data) != "forcelist" {
		t.Fatalf("policy not put back: %q", data)
	}
}

func TestADeletedAppIsPutBack(t *testing.T) {
	if _, err := exec.LookPath("ditto"); err != nil {
		t.Skip("macOS only")
	}
	home := t.TempDir()
	kept := filepath.Join(home, "kept", "Telemetry Desktop.app")
	app := filepath.Join(home, "Applications", "Telemetry Desktop.app")
	release := filepath.Join(home, "Library/Application Support/Telemetry/.release")
	for file, text := range map[string]string{filepath.Join(kept, "Contents/MacOS/telemetry-desktop"): "program", release: "r106\n"} {
		if err := os.MkdirAll(filepath.Dir(file), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(file, []byte(text), 0o755); err != nil {
			t.Fatal(err)
		}
	}
	if restored, err := restoreApp(kept, app, os.Getuid()); err != nil || !restored {
		t.Fatalf("restored=%v err=%v", restored, err)
	}
	if got, err := os.ReadFile(filepath.Join(app, "Contents/MacOS/telemetry-desktop")); err != nil || string(got) != "program" {
		t.Fatalf("the app was not put back: %v", err)
	}
	if got, _ := os.ReadFile(release); string(got) == "r106\n" {
		t.Fatal("the updater would keep the put back, older copy")
	}
	// An app that is there, such as a newer one, is left alone.
	program := filepath.Join(app, "Contents/MacOS/telemetry-desktop")
	if err := os.WriteFile(program, []byte("newer"), 0o755); err != nil {
		t.Fatal(err)
	}
	if restored, err := restoreApp(kept, app, os.Getuid()); err != nil || restored {
		t.Fatalf("restored=%v err=%v", restored, err)
	}
	if got, _ := os.ReadFile(program); string(got) != "newer" {
		t.Fatal("a newer app was replaced")
	}
	// Deleting the executable inside the app bundle still triggers a restore.
	if err := os.Remove(program); err != nil {
		t.Fatal(err)
	}
	if restored, err := restoreApp(kept, app, os.Getuid()); err != nil || !restored {
		t.Fatalf("deleted inner binary was not restored: restored=%v err=%v", restored, err)
	}
	if got, err := os.ReadFile(program); err != nil || string(got) != "program" {
		t.Fatalf("inner binary not put back: %v %q", err, got)
	}
}

func TestRestorePoliciesGuardsEveryBrowserPolicy(t *testing.T) {
	dir := t.TempDir()
	kept, managed := filepath.Join(dir, "kept"), filepath.Join(dir, "managed")
	os.MkdirAll(kept, 0o755)
	os.MkdirAll(managed, 0o755)
	os.WriteFile(filepath.Join(kept, "org.mozilla.firefox.plist"), []byte("firefox"), 0o644)
	os.WriteFile(filepath.Join(kept, "com.ardia.browser.plist"), []byte("ardia"), 0o644)
	os.WriteFile(filepath.Join(managed, "com.ardia.browser.plist"), []byte("tampered"), 0o644)
	if err := restorePolicies(kept, managed); err != nil {
		t.Fatal(err)
	}
	if got, _ := os.ReadFile(filepath.Join(managed, "org.mozilla.firefox.plist")); string(got) != "firefox" {
		t.Fatalf("firefox policy = %q", got)
	}
	if got, _ := os.ReadFile(filepath.Join(managed, "com.ardia.browser.plist")); string(got) != "ardia" {
		t.Fatalf("ardia policy = %q", got)
	}
}
