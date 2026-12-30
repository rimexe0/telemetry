package store

import (
	"strings"
	"testing"
	"time"

	"github.com/rimexe0/telemetry/internal/policy"
)

func TestPostsADayLoosenLikeOtherRules(t *testing.T) {
	config := policy.Config{Timezone: "Europe/Istanbul", PostLimit: policy.PostLimit{PerDay: 100}}
	now := time.Now().UTC()
	for perDay, looser := range map[int]bool{0: true, 50: false, 100: false, 101: true} {
		change := ScheduleChange{PostLimit: &policy.PostLimit{PerDay: perDay}}
		if got := scheduleLoosens(config, change, now); got != looser {
			t.Errorf("100 to %d loosens = %v, want %v", perDay, got, looser)
		}
	}
	if scheduleLoosens(policy.Config{}, ScheduleChange{PostLimit: &policy.PostLimit{PerDay: 100}}, now) {
		t.Error("the first limit is no loosening")
	}
	if text := describeSchedule(ScheduleChange{PostLimit: &policy.PostLimit{}}, false); !strings.Contains(text, "posts a day") {
		t.Errorf("described as %q", text)
	}
	raised := config.WithPostLimit(policy.PostLimit{PerDay: 300}, now)
	if waitingRules(raised, now)["post_limit"] == "" {
		t.Error("a waiting limit is not listed")
	}
}
