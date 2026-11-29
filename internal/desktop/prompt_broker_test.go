package desktop

import (
	"testing"
	"time"
)

func TestPromptBrokerNeedsTheMenuBarApp(t *testing.T) {
	broker := &PromptBroker{}
	if got := broker.Prompt("Title", "", []string{"OK"}, time.Second); got != -1 {
		t.Fatalf("prompt without a menu bar app = %d, want -1", got)
	}
	if broker.Showing() {
		t.Fatal("a prompt no app can show was kept")
	}
}

func TestPromptBrokerPassesTheAnswer(t *testing.T) {
	broker := &PromptBroker{}
	if broker.Pending(time.Now()) != nil {
		t.Fatal("pending before any prompt")
	}
	result := make(chan int, 1)
	go func() {
		result <- broker.Prompt("Grayscale is off", "detail", []string{"Keep", "Switch back"}, 5*time.Second)
	}()
	var pending *PendingNotice
	for deadline := time.Now().Add(2 * time.Second); time.Now().Before(deadline); time.Sleep(10 * time.Millisecond) {
		if pending = broker.Pending(time.Now()); pending != nil {
			break
		}
	}
	if pending == nil || pending.Title != "Grayscale is off" || len(pending.Options) != 2 {
		t.Fatalf("pending = %+v", pending)
	}
	if broker.Prompt("Another", "", []string{"OK"}, time.Second) != -1 {
		t.Fatal("a second prompt was taken while one waits")
	}
	if broker.Answer(pending.ID+1, 0) {
		t.Fatal("answer to another prompt was taken")
	}
	if !broker.Answer(pending.ID, 1) {
		t.Fatal("answer refused")
	}
	if got := <-result; got != 1 {
		t.Fatalf("choice = %d, want 1", got)
	}
	if broker.Showing() {
		t.Fatal("answered prompt still waiting")
	}
}

func TestPromptBrokerTimesOut(t *testing.T) {
	broker := &PromptBroker{}
	broker.Pending(time.Now())
	if got := broker.Prompt("Turn", "", []string{"OK"}, 50*time.Millisecond); got != -1 {
		t.Fatalf("unanswered = %d", got)
	}
	if broker.Pending(time.Now()) != nil {
		t.Fatal("timed-out prompt still pending")
	}
}
