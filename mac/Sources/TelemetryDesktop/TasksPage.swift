import SwiftUI
import TelemetryCore

let taskKinds: [(kind: String, label: String)] = [("one_off", "One-off"), ("repeating", "Repeating"), ("progressing", "Progressing")]

func kindLabel(_ kind: String) -> String { taskKinds.first { $0.kind == kind }?.label ?? kind }

/// Goals (with the goals each serves) and tasks. Content first; a small
/// Edit makes the same rows editable in place, and Done sends what changed.
struct TasksPage: View {
    @ObservedObject var store: DataStore
    @ObservedObject var nav: Navigation
    private var editing: Bool { nav.editingTasks }

    var body: some View {
        Form {
            GoalsSection(store: store, editing: editing)
            TasksSection(store: store, editing: editing)
        }
        .formStyle(.grouped)
        .navigationTitle("Tasks and goals")
        .toolbar {
            ToolbarItem {
                Button(editing ? "Done" : "Edit") {
                    if editing { NotificationCenter.default.post(name: .commitEdits, object: nil) }
                    nav.editingTasks.toggle()
                }
            }
        }
    }
}

extension Notification.Name {
    /// Done was pressed: rows send what changed.
    static let commitEdits = Notification.Name("TelemetryCommitEdits")
}

struct GoalsSection: View {
    @ObservedObject var store: DataStore
    let editing: Bool
    @State private var newGoal = ""

    var body: some View {
        let active = store.goals.filter { !$0.archived }
        let archived = store.goals.filter(\.archived)
        Section("Goals") {
            if !store.loaded.contains("goals") && active.isEmpty {
                PlaceholderRows(count: 2)
            } else if active.isEmpty && !editing {
                Text("No goals yet.").foregroundStyle(.secondary)
            }
            ForEach(active) { goal in
                if editing && goal.id > 0 {
                    GoalEditor(store: store, goal: goal)
                } else {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(goal.title)
                        let serves = servesText(goal)
                        if !serves.isEmpty { Text("Serves \(serves)").font(.caption).foregroundStyle(.secondary) }
                    }
                    .opacity(goal.id > 0 ? 1 : 0.6)
                }
            }
            if editing || active.isEmpty {
                HStack {
                    TextField("New goal", text: $newGoal).onSubmit(add)
                    Button("Add", action: add).disabled(newGoal.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            if editing && !archived.isEmpty {
                DisclosureGroup("Archived (\(archived.count))") {
                    ForEach(archived) { goal in
                        LabeledContent(goal.title) {
                            Button("Bring back") { store.changeGoal(goal.id, ["archived": false]) { $0.archivedAt = nil } }
                        }
                    }
                }
            }
        }
    }

    private func add() {
        store.addGoal(newGoal)
        newGoal = ""
    }

    private func servesText(_ goal: Goal) -> String {
        (goal.serves ?? []).compactMap { id in store.goals.first { $0.id == id && !$0.archived }?.title }.joined(separator: ", ")
    }
}

struct GoalEditor: View {
    @ObservedObject var store: DataStore
    let goal: Goal
    @State private var draft: Goal

    init(store: DataStore, goal: Goal) {
        self.store = store
        self.goal = goal
        _draft = State(initialValue: goal)
    }

    var body: some View {
        HStack {
            TextField("Goal", text: $draft.title).labelsHidden()
            Menu(draft.serves?.isEmpty == false ? "Serves \(draft.serves!.count)" : "Serves…") {
                ForEach(store.goals.filter { !$0.archived && $0.id != goal.id && $0.id > 0 }) { other in
                    Toggle(other.title, isOn: Binding(
                        get: { draft.serves?.contains(other.id) ?? false },
                        set: { on in
                            var serves = Set(draft.serves ?? [])
                            if on { serves.insert(other.id) } else { serves.remove(other.id) }
                            draft.serves = serves.sorted()
                        }))
                }
            }
            .fixedSize()
            Button("Archive") { store.changeGoal(goal.id, ["archived": true]) { $0.archivedAt = JSON.format(Date()) } }
        }
        .onReceive(NotificationCenter.default.publisher(for: .commitEdits)) { _ in commit() }
    }

    private func commit() {
        var fields: [String: Any] = [:]
        let title = draft.title.trimmingCharacters(in: .whitespaces)
        if title != goal.title && !title.isEmpty { fields["title"] = title }
        if (draft.serves ?? []) != (goal.serves ?? []) { fields["serves"] = draft.serves ?? [] }
        guard !fields.isEmpty else { return }
        store.changeGoal(goal.id, fields) { $0.title = title.isEmpty ? goal.title : title; $0.serves = draft.serves }
    }
}

struct TasksSection: View {
    @ObservedObject var store: DataStore
    let editing: Bool
    @State private var newTask = ""
    @State private var newKind = "repeating"
    @State private var newGoal: Int64?
    @State private var newMinutes = 30

    var body: some View {
        let active = store.tasks.filter { !$0.archived }
        let archived = store.tasks.filter(\.archived)
        Section("Tasks") {
            if !store.loaded.contains("tasks") && active.isEmpty {
                PlaceholderRows()
            } else if active.isEmpty && !editing {
                Text("No tasks yet.").foregroundStyle(.secondary)
            }
            if !editing {
                ForEach(active) { task in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(task.title)
                        Text(line(task)).font(.caption).foregroundStyle(.secondary)
                    }
                    .opacity(task.id > 0 ? 1 : 0.6)
                }
            }
            if editing || active.isEmpty {
                TextField("New task", text: $newTask, prompt: Text("Title")).onSubmit(add)
                Picker("Kind", selection: $newKind) { ForEach(taskKinds, id: \.kind) { Text($0.label).tag($0.kind) } }
                GoalPicker(store: store, goal: $newGoal)
                Stepper("Usually \(newMinutes) min", value: $newMinutes, in: 5...600, step: 5)
                HStack {
                    Spacer()
                    Button("Add task", action: add).disabled(newTask.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        if editing {
            ForEach(active) { task in
                if task.id > 0 {
                    Section(task.title) { TaskEditor(store: store, task: task) }
                }
            }
            if !archived.isEmpty {
                Section {
                    DisclosureGroup("Archived (\(archived.count))") {
                        ForEach(archived) { task in
                            LabeledContent(task.title) {
                                Button("Bring back") { store.changeTask(task.id, ["archived": false]) { $0.archivedAt = nil } }
                            }
                        }
                    }
                }
            }
        }
    }

    private func add() {
        store.addTask(newTask, kind: newKind, goal: newGoal, minutes: newMinutes)
        newTask = ""
    }

    private func line(_ task: WorkTask) -> String {
        var parts: [String] = []
        if let goal = store.goals.first(where: { $0.id == task.goalId }) { parts.append(goal.title) }
        parts.append(kindLabel(task.kind))
        if task.kind == "repeating" { parts.append(Weekdays.summary(task.weekdays)) }
        if task.defaultMinutes > 0 { parts.append("usually " + Days.minutes(Double(task.defaultMinutes))) }
        return parts.joined(separator: " · ")
    }
}

struct GoalPicker: View {
    @ObservedObject var store: DataStore
    @Binding var goal: Int64?
    var body: some View {
        Picker("Goal", selection: $goal) {
            Text("No goal").tag(Int64?.none)
            ForEach(store.goals.filter { !$0.archived && $0.id > 0 }) { Text($0.title).tag(Optional($0.id)) }
        }
    }
}

struct TaskEditor: View {
    @ObservedObject var store: DataStore
    let task: WorkTask
    @State private var draft: WorkTask

    init(store: DataStore, task: WorkTask) {
        self.store = store
        self.task = task
        _draft = State(initialValue: task)
    }

    var body: some View {
        Group {
            TextField("Title", text: $draft.title)
            Picker("Kind", selection: $draft.kind) { ForEach(taskKinds, id: \.kind) { Text($0.label).tag($0.kind) } }
            GoalPicker(store: store, goal: $draft.goalId)
            if draft.kind == "repeating" {
                LabeledContent("Days") { WeekdayPicker(days: Binding(get: { draft.weekdays ?? [] }, set: { draft.weekdays = $0 })) }
            }
            Stepper("Usually \(draft.defaultMinutes) min", value: $draft.defaultMinutes, in: 5...1440, step: 5)
            DisclosureGroup("Advanced") {
                Stepper("Minimum \(draft.minMinutes) min", value: $draft.minMinutes, in: 1...1440, step: 5)
                Stepper("Maximum \(draft.maxMinutes) min", value: $draft.maxMinutes, in: 1...1440, step: 5)
                Stepper("Level 2 at \(draft.level2Minutes.map { "\($0) min" } ?? "half")",
                        value: Binding(get: { draft.level2Minutes ?? 0 }, set: { draft.level2Minutes = $0 > 0 ? $0 : nil }), in: 0...1440, step: 5)
                Stepper("Level 3 at \(draft.level3Minutes.map { "\($0) min" } ?? "target")",
                        value: Binding(get: { draft.level3Minutes ?? 0 }, set: { draft.level3Minutes = $0 > 0 ? $0 : nil }), in: 0...1440, step: 5)
                TextField("Notes", text: Binding(get: { draft.notes ?? "" }, set: { draft.notes = $0 }), axis: .vertical)
            }
            HStack {
                if !(draft.minMinutes <= draft.defaultMinutes && draft.defaultMinutes <= draft.maxMinutes) {
                    Text("Minimum ≤ usually ≤ maximum.").font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                Button("Archive") { store.changeTask(task.id, ["archived": true]) { $0.archivedAt = JSON.format(Date()) } }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .commitEdits)) { _ in commit() }
    }

    private func commit() {
        guard draft != task, !draft.title.trimmingCharacters(in: .whitespaces).isEmpty,
              draft.minMinutes <= draft.defaultMinutes, draft.defaultMinutes <= draft.maxMinutes else { return }
        var fields: [String: Any] = [:]
        if draft.title != task.title { fields["title"] = draft.title.trimmingCharacters(in: .whitespaces) }
        if draft.kind != task.kind { fields["kind"] = draft.kind }
        if draft.goalId != task.goalId { fields["goal_id"] = draft.goalId ?? 0 }
        if (draft.weekdays ?? []) != (task.weekdays ?? []) { fields["weekdays"] = draft.weekdays ?? [] }
        if draft.minMinutes != task.minMinutes { fields["min_minutes"] = draft.minMinutes }
        if draft.maxMinutes != task.maxMinutes { fields["max_minutes"] = draft.maxMinutes }
        if draft.defaultMinutes != task.defaultMinutes { fields["default_minutes"] = draft.defaultMinutes }
        if draft.level2Minutes != task.level2Minutes { fields["level2_minutes"] = draft.level2Minutes ?? 0 }
        if draft.level3Minutes != task.level3Minutes { fields["level3_minutes"] = draft.level3Minutes ?? 0 }
        if (draft.notes ?? "") != (task.notes ?? "") { fields["notes"] = draft.notes ?? "" }
        guard !fields.isEmpty else { return }
        let next = draft
        store.changeTask(task.id, fields) { $0 = next }
    }
}
