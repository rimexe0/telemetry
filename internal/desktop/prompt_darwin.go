//go:build darwin

package desktop

import "time"

// On macOS a prompt is no longer a card of its own at the top of the screen
// (owner decision 2026-11-29: notices live in the menu bar only). The menu
// bar app inside the same bundle reads the waiting prompt through the local
// API and sends back the button pressed; see PendingPrompt and AnswerPrompt.
var menuBar = &PromptBroker{}

// Prompt hands a prompt to the menu bar app and returns the index of the
// button pressed, or -1 when it went away unanswered, no menu bar app is
// running, or another prompt is already waiting.
func Prompt(title, detail string, options []string, timeout time.Duration) int {
	return menuBar.Prompt(title, detail, options, timeout)
}

// PromptSupported reports whether a menu bar app shows prompts now.
func PromptSupported() bool { return menuBar.Listening(time.Now()) }

// PromptShowing reports whether a prompt is waiting, so another one would
// not be given now.
func PromptShowing() bool { return menuBar.Showing() }

// PendingPrompt is the prompt waiting for the menu bar app, if any; asking
// counts as the menu bar app being there.
func PendingPrompt() *PendingNotice { return menuBar.Pending(time.Now()) }

// AnswerPrompt passes the button pressed on prompt id; -1 dismisses it.
func AnswerPrompt(id int64, choice int) bool { return menuBar.Answer(id, choice) }
