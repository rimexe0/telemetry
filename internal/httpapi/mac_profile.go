package httpapi

import (
	"encoding/json"
	"net/http"
	"os"
	"time"
)

// macProfileLife is how long a profile waits to be taken.
const macProfileLife = time.Hour

// macProfile hands over the profile that enrolls a Mac in the owner's own
// device management, made on this server by telemetryd manage-mac. It holds
// that Mac's private identity, so:
//   - only the owner signed in themselves gets it, not a paired device, whose
//     sessions count as the owner's elsewhere;
//   - it is taken once and within an hour, and then it is gone from here;
//   - the owner says that they read what it does.
//
// GET says whether one waits; POST takes it.
func (s *Server) macProfile(writer http.ResponseWriter, request *http.Request) {
	if !s.panelSessionAuthorized(request) && (s.config.OwnerAuthorized == nil || !s.config.OwnerAuthorized(request)) {
		writeError(writer, http.StatusUnauthorized, "unauthorized", "sign in to the panel yourself; a paired device cannot take this")
		return
	}
	writer.Header().Set("Cache-Control", "no-store")
	path := s.config.MacProfile
	var expires time.Time
	if info, err := os.Stat(path); path != "" && err == nil && info.Mode().IsRegular() && info.Size() < 1<<20 {
		if expires = info.ModTime().Add(macProfileLife).UTC(); time.Now().After(expires) {
			os.Remove(path)
			expires = time.Time{}
		}
	}
	if request.Method == http.MethodGet {
		reply := map[string]any{"ready": !expires.IsZero()}
		if !expires.IsZero() {
			reply["expires_at"] = expires
		}
		writeJSON(writer, http.StatusOK, reply)
		return
	}
	var input struct {
		Understood bool `json:"understood"`
	}
	if json.NewDecoder(http.MaxBytesReader(writer, request.Body, 1<<10)).Decode(&input) != nil || !input.Understood {
		writeError(writer, http.StatusBadRequest, "not_confirmed", "read what the profile does and confirm it first")
		return
	}
	if expires.IsZero() {
		writeError(writer, http.StatusNotFound, "no_profile", "there is no profile waiting; make one on the server with telemetryd manage-mac")
		return
	}
	// Moved aside first, so two requests cannot both take it.
	taken := path + ".taken"
	if err := os.Rename(path, taken); err != nil {
		writeError(writer, http.StatusNotFound, "no_profile", "the profile was just taken")
		return
	}
	content, err := os.ReadFile(taken)
	os.Remove(taken)
	if err != nil {
		writeError(writer, http.StatusServiceUnavailable, "unreadable", "the profile could not be read; make a new one on the server")
		return
	}
	writer.Header().Set("Content-Type", "application/x-apple-aspen-config")
	writer.Header().Set("Content-Disposition", `attachment; filename="Telemetry.mobileconfig"`)
	writer.Write(content)
}
