package main

import (
	"flag"
	"fmt"
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
)

// guard starts the collector's launchd job again when it is not loaded, or
// is loaded but launchd can no longer start it. It runs every minute twice
// over: as the owner (com.rime.telemetry.guard) and as the system
// (com.rime.telemetry.watchdog, see install-watchdog.sh), so stopping the
// collector takes more than unloading it or switching it off in Login Items.
// The collector's own KeepAlive restarts it after a crash or a quit, but not
// after it was unloaded, which is how it was stopped for nine days in October
// 2026. Telemetry itself stays an ordinary app of the owner's.
//
// Run as the system, -uid names the owner whose collector is watched, and
// -restore is a copy of the collector's job file kept where only the system
// can write, put back when the owner's copy is deleted.
func guard(arguments []string) error {
	flags := flag.NewFlagSet("guard", flag.ExitOnError)
	label := flags.String("label", "com.rime.telemetry.desktop", "the collector's launchd label")
	plist := flags.String("plist", os.ExpandEnv("$HOME/Library/LaunchAgents/com.rime.telemetry.desktop.plist"), "the collector's launchd job file")
	uid := flags.Int("uid", os.Getuid(), "the user whose collector is watched")
	restore := flags.String("restore", "", "a copy of the job file to put back when -plist is missing")
	policy := flags.String("policy", "", "the browser policy file the extension is installed by")
	policySource := flags.String("policy-source", "", "the system's copy of the policy file, put back when -policy differs")
	policiesDir := flags.String("policies-dir", "", "the managed preferences directory for browser policies")
	policiesSource := flags.String("policies-source", "", "the system's copies of browser policies, put back into -policies-dir when changed or missing")
	app := flags.String("app", "", "the collector's app")
	appSource := flags.String("app-source", "", "the system's copy of the app, put back when -app is missing")
	flags.Parse(arguments)
	if runtime.GOOS != "darwin" {
		return fmt.Errorf("guard runs on macOS only")
	}
	// Every run: a changed or deleted policy lets the extension be removed.
	if *policy != "" && *policySource != "" {
		if err := restorePolicy(*policySource, *policy); err != nil {
			log.Printf("guard: %v", err)
		}
	}
	if *policiesDir != "" && *policiesSource != "" {
		if err := restorePolicies(*policiesSource, *policiesDir); err != nil {
			log.Printf("guard: %v", err)
		}
	}
	// Deleting the app (or an executable inside it) is no quicker way out than
	// asking the settings lock to open (owner request 2027-01-02);
	// remove-watchdog.sh is the way out.
	restoredApp := false
	if *app != "" && *appSource != "" {
		var err error
		if restoredApp, err = restoreApp(*appSource, *app, *uid); err != nil {
			log.Printf("guard: %v", err)
		}
	}
	domain := fmt.Sprintf("gui/%d", *uid)
	// Nobody logged in to the screen: there is nothing to start.
	if exec.Command("launchctl", "print", domain).Run() != nil {
		return nil
	}
	output, err := exec.Command("launchctl", "print", domain+"/"+*label).CombinedOutput()
	action := guardAction(err == nil, string(output))
	if restoredApp && action == "" {
		action = "reload"
	}
	if action == "" {
		return nil
	}
	if *restore != "" {
		if err := restoreJob(*restore, *plist, *uid); err != nil {
			log.Printf("guard: %v", err)
		}
	}
	if action == "reload" {
		log.Printf("guard: launchd cannot start %s; loading it again", *label)
		exec.Command("launchctl", "bootout", domain+"/"+*label).Run()
		for exec.Command("launchctl", "print", domain+"/"+*label).Run() == nil {
			// bootout returns before the job is gone.
			exec.Command("sleep", "0.5").Run()
		}
	} else {
		log.Printf("guard: %s is not loaded; starting it", *label)
	}
	// A job disabled with launchctl or in Login Items stays unloadable until
	// enabled.
	if output, err := exec.Command("launchctl", "enable", domain+"/"+*label).CombinedOutput(); err != nil {
		log.Printf("guard: enable: %v %s", err, output)
	}
	if output, err := exec.Command("launchctl", "bootstrap", domain, *plist).CombinedOutput(); err != nil {
		return fmt.Errorf("guard: could not start %s: %v %s", *label, err, output)
	}
	log.Printf("guard: started %s", *label)
	return nil
}

// guardAction decides from `launchctl print` what the job needs: "" when it
// is running or launchd is restarting it as usual, "bootstrap" when it is
// not loaded, and "reload" when it is loaded but launchd refuses to start it
// (exit 78 after its program was replaced).
func guardAction(loaded bool, printed string) string {
	if !loaded {
		return "bootstrap"
	}
	if strings.Contains(printed, "state = running") {
		return ""
	}
	if strings.Contains(printed, "spawn failed") || strings.Contains(printed, "last exit code = 78") {
		return "reload"
	}
	return ""
}

// restorePolicy puts the system's copy of the browser policy back when it is
// missing or was changed, so the extension cannot be removed from the browser.
func restorePolicy(source, target string) error {
	wanted, err := os.ReadFile(source)
	if err != nil {
		return fmt.Errorf("read the kept policy: %w", err)
	}
	if current, err := os.ReadFile(target); err == nil && string(current) == string(wanted) {
		return nil
	}
	if err := os.WriteFile(target, wanted, 0o644); err != nil {
		return fmt.Errorf("put back %s: %w", target, err)
	}
	log.Printf("guard: put back %s", target)
	return nil
}

// restorePolicies puts back every kept browser policy in sourceDir that is
// missing or changed in targetDir.
func restorePolicies(sourceDir, targetDir string) error {
	entries, err := os.ReadDir(sourceDir)
	if err != nil {
		return fmt.Errorf("read kept policies: %w", err)
	}
	var firstErr error
	for _, entry := range entries {
		if entry.IsDir() || !strings.HasSuffix(entry.Name(), ".plist") {
			continue
		}
		if err := restorePolicy(filepath.Join(sourceDir, entry.Name()), filepath.Join(targetDir, entry.Name())); err != nil && firstErr == nil {
			firstErr = err
		}
	}
	return firstErr
}

// appIntact reports whether target still has every executable present in
// source, so deleting a binary inside the app bundle triggers a restore too.
func appIntact(source, target string) bool {
	if _, err := os.Stat(target); err != nil {
		return false
	}
	for _, rel := range []string{"Contents/MacOS/telemetry-desktop", "Contents/Helpers/telemetry-desktop"} {
		if _, err := os.Stat(filepath.Join(source, rel)); err != nil {
			continue
		}
		info, err := os.Stat(filepath.Join(target, rel))
		if err != nil || info.IsDir() || info.Size() == 0 {
			return false
		}
	}
	return true
}

// restoreApp puts the system's copy of the app back when the owner's is
// missing or has a deleted executable. The updater is made to bring the newest
// release afterwards.
func restoreApp(source, target string, uid int) (bool, error) {
	if appIntact(source, target) {
		return false, nil
	}
	if _, err := os.Stat(source); err != nil {
		return false, fmt.Errorf("the kept app: %w", err)
	}
	if err := os.RemoveAll(target); err != nil {
		return false, fmt.Errorf("clear broken %s: %w", target, err)
	}
	if output, err := exec.Command("ditto", source, target).CombinedOutput(); err != nil {
		return false, fmt.Errorf("put back %s: %v %s", target, err, output)
	}
	if os.Getuid() == 0 && uid != 0 {
		if output, err := exec.Command("chown", "-R", strconv.Itoa(uid)+":staff", target).CombinedOutput(); err != nil {
			return false, fmt.Errorf("give back %s: %v %s", target, err, output)
		}
	}
	release := filepath.Join(filepath.Dir(filepath.Dir(target)), "Library/Application Support/Telemetry/.release")
	if _, err := os.Stat(release); err == nil {
		if err := os.WriteFile(release, []byte("put back\n"), 0o644); err != nil {
			log.Printf("guard: %v", err)
		}
	}
	log.Printf("guard: put back %s", target)
	return true, nil
}

// restoreJob puts the system's copy of the job file back when the owner's
// is missing, owned by the owner so launchd loads it for them.
func restoreJob(source, target string, uid int) error {
	if _, err := os.Stat(target); err == nil {
		return nil
	}
	data, err := os.ReadFile(source)
	if err != nil {
		return fmt.Errorf("read the kept job file: %w", err)
	}
	if err := os.WriteFile(target, data, 0o644); err != nil {
		return fmt.Errorf("put back %s: %w", target, err)
	}
	log.Printf("guard: put back %s", target)
	if os.Getuid() == 0 && uid != 0 {
		gid := uid
		if output, err := exec.Command("id", "-g", strconv.Itoa(uid)).Output(); err == nil {
			if parsed, err := strconv.Atoi(strings.TrimSpace(string(output))); err == nil {
				gid = parsed
			}
		}
		return os.Chown(target, uid, gid)
	}
	return nil
}
