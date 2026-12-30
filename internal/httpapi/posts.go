package httpapi

import (
	"context"
	"encoding/json"
	"time"

	"github.com/rimexe0/telemetry/internal/policy"
	"github.com/rimexe0/telemetry/internal/store"
)

// postsSeen is how many of the day's posts each computer has shown. A
// computer takes the others' from what it may still show, so the limit holds
// for all of them together.
type postsSeen struct {
	Day     string         `json:"day"`
	Devices map[string]int `json:"devices"`
}

// postsSeenNow reads the counts the computers sent for the day in force, or
// nil without a limit. It is left out of the fingerprint: every post seen
// would wake every device, and computers ask again each minute anyway.
func (s *Server) postsSeenNow(ctx context.Context, posts *policy.DayPosts) (*postsSeen, error) {
	if posts == nil || s.config.ListDevices == nil {
		return nil, nil
	}
	day, err := time.Parse("2006-01-02", posts.Day)
	if err != nil {
		return nil, err
	}
	devices, err := s.config.ListDevices(ctx)
	if err != nil {
		return nil, err
	}
	seen := &postsSeen{Day: posts.Day, Devices: map[string]int{}}
	until := day.Add(24 * time.Hour)
	for _, device := range devices {
		if device.RevokedAt != nil {
			continue
		}
		rows, err := s.repository.QueryObservations(ctx, store.Query{SourceInstanceKey: "telemetry-desktop:" + device.DeviceID + ":posts", From: &day, To: &until, Limit: 1})
		if err != nil {
			return nil, err
		}
		for _, row := range rows {
			var payload struct {
				Day   string `json:"day"`
				Posts int    `json:"posts"`
			}
			if row.Kind == "desktop.posts_seen" && json.Unmarshal(row.OriginalPayload, &payload) == nil && payload.Day == posts.Day && payload.Posts > 0 {
				seen.Devices[device.DeviceID] = payload.Posts
			}
		}
	}
	return seen, nil
}
