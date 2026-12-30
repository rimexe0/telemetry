package main

import (
	"errors"
	"fmt"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"

	"github.com/rimexe0/telemetry/deploy"
)

// manageMac runs the managed Mac setup this server carries:
//
//	telemetryd manage-mac            explain, ask, then set it up
//	telemetryd manage-mac --explain  only explain
//	telemetryd manage-mac --remove   stop it on this server
//
// The files are written out first, so they can be read before saying yes.
func manageMac(home string, args []string) (int, error) {
	folder := filepath.Join(home, "mdm", "setup")
	err := fs.WalkDir(deploy.ManagedMac, ".", func(path string, entry fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		target := filepath.Join(folder, filepath.FromSlash(path))
		if entry.IsDir() {
			return os.MkdirAll(target, 0o700)
		}
		content, err := deploy.ManagedMac.ReadFile(path)
		if err != nil {
			return err
		}
		return os.WriteFile(target, content, 0o600)
	})
	if err != nil {
		return 1, fmt.Errorf("write the setup to %s: %w", folder, err)
	}
	command := exec.Command("bash", append([]string{filepath.Join(folder, "mdm", "install-mdm.sh")}, args...)...)
	command.Stdin, command.Stdout, command.Stderr = os.Stdin, os.Stdout, os.Stderr
	err = command.Run()
	var exit *exec.ExitError
	if errors.As(err, &exit) {
		return exit.ExitCode(), nil
	}
	if err != nil {
		return 1, err
	}
	return 0, nil
}
