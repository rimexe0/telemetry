package httpapi

import (
	"net/http"
	"os"
	"time"
)

// macProfile hands the signed-in owner the profile that enrolls a Mac in
// their own device management, made on this server by
// deploy/mdm/install-mdm.sh. With ?check=1 it only says whether there is one.
// The file holds that Mac's private identity, so it is never cached.
func (s *Server) macProfile(writer http.ResponseWriter, request *http.Request) {
	if !s.ownerAuthorized(request) {
		writeError(writer, http.StatusUnauthorized, "unauthorized", "owner credentials are required")
		return
	}
	var content []byte
	var madeAt time.Time
	if info, err := os.Stat(s.config.MacProfile); s.config.MacProfile != "" && err == nil && info.Mode().IsRegular() && info.Size() < 1<<20 {
		if content, err = os.ReadFile(s.config.MacProfile); err != nil {
			content = nil
		}
		madeAt = info.ModTime().UTC()
	}
	writer.Header().Set("Cache-Control", "no-store")
	if request.URL.Query().Get("check") == "1" {
		reply := map[string]any{"ready": len(content) > 0}
		if len(content) > 0 {
			reply["made_at"] = madeAt
		}
		writeJSON(writer, http.StatusOK, reply)
		return
	}
	if len(content) == 0 {
		writeError(writer, http.StatusNotFound, "no_profile", "run the setup on the server first: curl -fsSL https://te.rime.cyou/i/manage | bash")
		return
	}
	writer.Header().Set("Content-Type", "application/x-apple-aspen-config")
	writer.Header().Set("Content-Disposition", `attachment; filename="Telemetry.mobileconfig"`)
	writer.Write(content)
}
