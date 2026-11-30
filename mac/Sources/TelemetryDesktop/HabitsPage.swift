import SwiftUI
import TelemetryCore

/// Habits: the year first (all habits together, then each with its runs),
/// today's ticks, and a small Edit that makes the rows editable in place.
struct HabitsPage: View {
    @ObservedObject var store: DataStore
    @ObservedObject var nav: Navigation
    private var editing: Bool { nav.editingHabits }
    @State private var newHabit = ""

    var body: some View {
        let active = store.habits.filter { !$0.isArchived }
        let archived = store.habits.filter(\.isArchived)
        Form {
            Section("The year") {
                if let map = store.heatmap {
                    YearGrid(values: map.combined.mapValues { $0 }, last: store.today)
                } else {
                    YearGrid(values: [:], last: store.today).redacted(reason: .placeholder)
                }
            }
            Section("Today") {
                if editing {
                    HStack {
                        TextField("New habit", text: $newHabit, prompt: Text("Name")).onSubmit(add)
                        Button("Add", action: add).disabled(newHabit.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                } else {
                    HabitTicks(store: store)
                }
            }
            if editing {
                ForEach(active) { habit in
                    if habit.id > 0 { Section(habit.name) { HabitEditor(store: store, habit: habit) } }
                }
                if !archived.isEmpty {
                    Section {
                        DisclosureGroup("Archived (\(archived.count))") {
                            ForEach(archived) { habit in
                                LabeledContent(habit.name) {
                                    Button("Bring back") { store.changeHabit(habit.id, ["archived": false]) { $0.archived = false; $0.archivedAt = nil } }
                                }
                            }
                        }
                    }
                }
            }
            if let map = store.heatmap, !editing {
                ForEach(map.habits.filter { habit in active.contains { $0.id == habit.id } }) { habit in
                    Section {
                        YearGrid(values: habit.days?.mapValues { status in
                            switch status {
                            case "done": return 1
                            case "missed": return 0
                            default: return nil
                            }
                        } ?? [:], last: store.today)
                    } header: {
                        HStack {
                            Text(habit.name)
                            Spacer()
                            // Runs only, never a "broken" streak.
                            Text("Current run \(habit.currentRun) · Longest \(habit.longestRun)")
                                .font(.caption).foregroundStyle(.secondary).monospacedDigit()
                        }
                    }
                }
            }
        }
        .formStyle(.grouped)
        .navigationTitle("Habits")
        .toolbar {
            ToolbarItem {
                Button(editing ? "Done" : "Edit") {
                    if editing { NotificationCenter.default.post(name: .commitEdits, object: nil) }
                    nav.editingHabits.toggle()
                }
            }
        }
    }

    private func add() {
        store.addHabit(newHabit)
        newHabit = ""
    }
}

/// A GitHub-style grid of a year: one column per week, one square per day,
/// darker for more done. Days without a scheduled habit stay empty.
struct YearGrid: View {
    /// 0...1 per day; nil or missing for a day with nothing scheduled.
    let values: [String: Double?]
    let last: String
    var days = 371

    var body: some View {
        let grid = HeatmapGrid(last: last, days: days)
        let columns = CGFloat(grid.weeks.count)
        // Fits the row: the squares shrink with the window, the labels stay.
        Canvas { context, size in
            let step = size.width / columns
            let cell = step * 0.8
            let top: CGFloat = 16
            var lastLabel = -10
            for month in grid.months() where month.column - lastLabel >= 3 {
                lastLabel = month.column
                context.draw(Text(month.name).font(.caption2).foregroundStyle(.secondary),
                             at: CGPoint(x: CGFloat(month.column) * step, y: 0), anchor: .topLeading)
            }
            for (column, week) in grid.weeks.enumerated() {
                for (row, day) in week.enumerated() {
                    guard let day else { continue }
                    let rect = CGRect(x: CGFloat(column) * step, y: top + CGFloat(row) * step, width: cell, height: cell)
                    let path = Path(roundedRect: rect, cornerRadius: cell * 0.22)
                    if let value = values[day] ?? nil {
                        context.fill(path, with: .color(value <= 0 ? Color.secondary.opacity(0.18) : Color.green.opacity(0.3 + 0.7 * value)))
                    } else {
                        context.fill(path, with: .color(Color.secondary.opacity(0.07)))
                    }
                    if day == last {
                        context.stroke(path, with: .color(.primary.opacity(0.5)), lineWidth: 1)
                    }
                }
            }
        }
        .aspectRatio(columns / (7 + 16 / 12), contentMode: .fit)
        .frame(maxWidth: columns * 14)
        .frame(maxWidth: .infinity)
        .accessibilityLabel("A year of habits")
    }
}

struct HabitEditor: View {
    @ObservedObject var store: DataStore
    let habit: Habit
    @State private var draft: Habit

    init(store: DataStore, habit: Habit) {
        self.store = store
        self.habit = habit
        _draft = State(initialValue: habit)
    }

    var body: some View {
        Group {
            TextField("Name", text: $draft.name)
            TextField("Group", text: Binding(get: { draft.group ?? "" }, set: { draft.group = $0 }), prompt: Text("Like Morning routine"))
            LabeledContent("Days") { WeekdayPicker(days: Binding(get: { draft.weekdays ?? [] }, set: { draft.weekdays = $0 })) }
            GoalPicker(store: store, goal: $draft.goalId)
            Picker("Feeds the task", selection: $draft.taskId) {
                Text("No task").tag(Int64?.none)
                ForEach(store.tasks.filter { !$0.archived && $0.id > 0 }) { Text($0.title).tag(Optional($0.id)) }
            }
            HStack {
                Spacer()
                Button("Archive") { store.changeHabit(habit.id, ["archived": true]) { $0.archived = true } }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .commitEdits)) { _ in commit() }
    }

    private func commit() {
        var fields: [String: Any] = [:]
        let name = draft.name.trimmingCharacters(in: .whitespaces)
        if name != habit.name && !name.isEmpty { fields["name"] = name }
        if (draft.weekdays ?? []) != (habit.weekdays ?? []) { fields["weekdays"] = draft.weekdays ?? [] }
        if (draft.group ?? "") != (habit.group ?? "") { fields["group"] = draft.group ?? "" }
        if draft.goalId != habit.goalId { fields["goal_id"] = draft.goalId ?? 0 }
        if draft.taskId != habit.taskId { fields["task_id"] = draft.taskId ?? 0 }
        guard !fields.isEmpty else { return }
        let next = draft
        store.changeHabit(habit.id, fields) { $0 = next }
    }
}
