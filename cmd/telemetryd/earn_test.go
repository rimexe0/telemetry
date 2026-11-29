package main

import "testing"

func TestParseDistractionsKeepsOnlyAskedItems(t *testing.T) {
	candidates := []labelCandidate{{Kind: "app", Match: "osu!", Minutes: 54}, {Kind: "site", Match: "kepigame.com", Minutes: 20}, {Kind: "app", Match: "Ghostty", Minutes: 90}}
	output := "thinking...\n{\"distractions\":[{\"kind\":\"app\",\"match\":\"OSU!\"},{\"kind\":\"site\",\"match\":\"kepigame.com\"},{\"kind\":\"site\",\"match\":\"github.com\"}]}"
	changes := parseDistractions(output, candidates)
	if len(changes) != 2 || changes[0].Match != "osu!" || changes[0].Label != "distraction" || changes[1].Kind != "site" {
		t.Fatalf("changes = %+v", changes)
	}
	if parseDistractions("no json", candidates) != nil {
		t.Fatal("no answer, no change")
	}
}
