package desktop

import (
	"sync"
	"time"
)

// listenWindow is how recently the menu bar app must have asked for prompts
// for one to be handed to it.
const listenWindow = 30 * time.Second

// PendingNotice is a prompt waiting in the menu bar.
type PendingNotice struct {
	ID      int64     `json:"id"`
	Title   string    `json:"title"`
	Detail  string    `json:"detail,omitempty"`
	Options []string  `json:"options"`
	Until   time.Time `json:"until"`
}

// PromptBroker holds at most one prompt for an app that shows it elsewhere,
// such as the macOS menu bar app, and waits for its answer.
type PromptBroker struct {
	mu      sync.Mutex
	next    int64
	pending *PendingNotice
	answer  chan int
	asked   time.Time
}

// Listening reports whether the app asked for prompts recently.
func (b *PromptBroker) Listening(now time.Time) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	return !b.asked.IsZero() && now.Sub(b.asked) < listenWindow
}

// Showing reports whether a prompt is waiting.
func (b *PromptBroker) Showing() bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.pending != nil
}

// Prompt waits for the answer to one prompt, -1 when it went unanswered.
func (b *PromptBroker) Prompt(title, detail string, options []string, timeout time.Duration) int {
	now := time.Now()
	b.mu.Lock()
	if b.pending != nil || b.asked.IsZero() || now.Sub(b.asked) >= listenWindow {
		b.mu.Unlock()
		return -1
	}
	b.next++
	answer := make(chan int, 1)
	b.pending = &PendingNotice{ID: b.next, Title: title, Detail: detail, Options: append([]string{}, options...), Until: now.Add(timeout).UTC()}
	b.answer = answer
	id := b.next
	b.mu.Unlock()
	select {
	case choice := <-answer:
		return choice
	case <-time.After(timeout):
		b.mu.Lock()
		if b.pending != nil && b.pending.ID == id {
			b.pending, b.answer = nil, nil
		}
		b.mu.Unlock()
		return -1
	}
}

// Pending returns the waiting prompt and notes that the app asked.
func (b *PromptBroker) Pending(now time.Time) *PendingNotice {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.asked = now
	if b.pending == nil {
		return nil
	}
	copied := *b.pending
	return &copied
}

// Answer passes choice to the prompt id; it reports whether it was waiting.
func (b *PromptBroker) Answer(id int64, choice int) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.pending == nil || b.pending.ID != id {
		return false
	}
	if choice >= len(b.pending.Options) {
		choice = -1
	}
	b.answer <- choice
	b.pending, b.answer = nil, nil
	return true
}
