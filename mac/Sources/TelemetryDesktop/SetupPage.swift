import ApplicationServices
import Combine
import SwiftUI
import TelemetryCore

/// Setup, the phone's steps for this Mac: welcome, permissions, goals,
/// tasks, habits, distractions and ready. Nothing is created unless it is
/// tapped; every suggestion starts off.
struct SetupFlow: View {
    @ObservedObject var model: AppModel
    @ObservedObject var store: DataStore
    @ObservedObject var nav: Navigation

    static let steps = ["Welcome", "Permissions", "Goals", "Tasks", "Habits", "Distractions", "Ready"]

    var body: some View {
        let step = min(max(nav.setupStep, 0), Self.steps.count - 1)
        VStack(spacing: 0) {
            Form { content(step) }
                .formStyle(.grouped)
            Divider()
            HStack {
                Button("Back") { nav.setupStep = step - 1 }.disabled(step == 0)
                Spacer()
                Text("\(step + 1) of \(Self.steps.count)").foregroundStyle(.secondary).monospacedDigit()
                Spacer()
                buttons(step)
            }
            .padding(12)
        }
        .navigationTitle("Setup")
        .navigationSubtitle(Self.steps[step])
    }

    @ViewBuilder
    private func content(_ step: Int) -> some View {
        switch step {
        case 0:
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Telemetry helps you start what you meant to do, notice drift, and come back after interruptions.")
                    Text("Your tasks earn distraction time. Work happens in pomodoros with real breaks. Habits and a recovery day keep the bar where you can reach it.")
                        .foregroundStyle(.secondary)
                    Text("Setup creates nothing by itself: you add what you want, and you can skip any step.")
                        .foregroundStyle(.secondary)
                }
                .padding(.vertical, 4)
            }
        case 1:
            PermissionsStep(model: model)
            ExtensionSetup(model: model, store: store)
        case 2:
            GoalsSection(store: store, editing: true)
        case 3:
            TasksSection(store: store, editing: true)
        case 4:
            Section { Text("Group them, or tie them to a task.").foregroundStyle(.secondary) }
            SetupHabits(store: store)
        case 5:
            Section { Text("When distractions open. Only what you switch on is saved.").foregroundStyle(.secondary) }
            EarnEditor(store: store, setup: true)
        default:
            Section {
                LabeledContent("Goals", value: "\(store.goals.filter { !$0.archived }.count)")
                LabeledContent("Tasks", value: "\(store.tasks.filter { !$0.archived }.count)")
                LabeledContent("Habits", value: "\(store.habits.filter { !$0.isArchived }.count)")
                let earn = store.setupEarn ?? store.policy?.earn ?? EarnConfig()
                LabeledContent("Before any window", value: earn.required.isEmpty ? "Any one habit" : "\(earn.required.count) items")
                LabeledContent("Unlocks", value: "\(earn.rules.count)")
                LabeledContent("Calm things", value: "\(earn.recovery.count)")
            }
        }
    }

    @ViewBuilder
    private func buttons(_ step: Int) -> some View {
        if step < Self.steps.count - 1 {
            Button(step == 0 ? "Set it up" : "Continue") { nav.setupStep = step + 1 }
                .buttonStyle(.borderedProminent)
                .keyboardShortcut(.defaultAction)
        } else if store.policy?.earn?.enabled == true {
            Button("Save") { finish(enabled: true) }.buttonStyle(.borderedProminent)
        } else {
            HStack {
                Button("Not yet") { finish(enabled: false) }
                Button("Turn on earned distractions") { finish(enabled: true) }.buttonStyle(.borderedProminent)
            }
        }
    }

    /// Sends the distractions settings as Settings does, only when they
    /// changed, and goes to Today.
    private func finish(enabled: Bool) {
        var next = store.setupEarn ?? store.policy?.earn ?? EarnConfig()
        next.enabled = enabled
        if var version = store.policy, next != (version.earn ?? EarnConfig()) {
            version.earn = next
            store.savePolicy(version, note: "Earned distractions set in the Mac app's setup")
        }
        store.setupEarn = nil
        nav.setupStep = 0
        nav.place = .today
    }
}

struct PermissionsStep: View {
    @ObservedObject var model: AppModel
    @ObservedObject var focus: FocusController
    @State private var trusted = AXIsProcessTrusted()
    private let timer = Timer.publish(every: 2, on: .main, in: .common).autoconnect()

    init(model: AppModel) {
        self.model = model
        focus = model.focus
    }

    var body: some View {
        Section("This Mac") {
            LabeledContent {
                if trusted {
                    Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
                } else {
                    Button("Open setting") { PermissionWatch.askAccessibility(demo: model.demo != nil) }
                }
            } label: {
                Text("Accessibility")
                Text("Lets Telemetry read window titles, so it can tell work from distractions.")
            }
            LabeledContent {
                if focus.available {
                    Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
                } else {
                    Button("Show steps") { model.navigation.settingsTab = .focus; model.navigation.place = .settings }
                }
            } label: {
                Text("Focus Shortcuts")
                Text("Two Shortcuts turn Focus on during work sessions, so other apps stay quiet.")
            }
        }
        .onReceive(timer) { _ in
            let now = AXIsProcessTrusted()
            if now != trusted { trusted = now }
        }
    }
}

struct SetupHabits: View {
    @ObservedObject var store: DataStore
    @State private var newHabit = ""
    var body: some View {
        Group {
        Section("Habits") {
            HStack {
                TextField("New habit", text: $newHabit, prompt: Text("Name")).onSubmit(add)
                Button("Add", action: add).disabled(newHabit.trimmingCharacters(in: .whitespaces).isEmpty)
            }
            ForEach(store.habits.filter { !$0.isArchived && $0.id <= 0 }) { Text($0.name).opacity(0.6) }
        }
        ForEach(store.habits.filter { !$0.isArchived && $0.id > 0 }) { habit in
            Section(habit.name) { HabitEditor(store: store, habit: habit) }
        }
        }
        .onDisappear { NotificationCenter.default.post(name: .commitEdits, object: nil) }
    }

    private func add() {
        store.addHabit(newHabit)
        newHabit = ""
    }
}
