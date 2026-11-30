import SwiftUI
import TelemetryCore

/// A day's plan, today or later: each task's minutes between its minimum
/// and maximum, the recovery-day switch, and Confirm. Edited in place; the
/// change is kept here and sent at once.
struct PlanPage: View {
    @ObservedObject var model: AppModel
    @ObservedObject var store: DataStore
    @ObservedObject var nav: Navigation
    @State private var draft: DayPlan?
    @State private var draftDay = ""
    @State private var edited = false

    private var day: String { nav.planDay ?? store.today }

    var body: some View {
        let dayBinding = Binding(get: { day }, set: { nav.planDay = $0 })
        Form {
            content
        }
        .formStyle(.grouped)
        .navigationTitle("Plan")
        .navigationSubtitle(Days.title(day, today: store.today))
        .toolbar {
            ToolbarItem(placement: .navigation) {
                DaySwitcher(day: dayBinding, today: store.today, earliest: store.today, latest: Days.shift(store.today, by: 6))
            }
        }
        .modifier(SwipeDays { by in
            let next = Days.shift(day, by: by)
            if next >= store.today && next <= Days.shift(store.today, by: 6) { nav.planDay = next }
        })
        .onAppear { sync() }
        .onChange(of: day) { _, _ in
            sync()
            Task { await store.refresh("plan", day: day) }
            // The next day is read ahead.
            Task { await store.refresh("plan", day: Days.shift(day, by: 1)) }
        }
        .onChange(of: store.plans[day]) { _, _ in if !edited { sync() } }
    }

    private func sync() {
        if draftDay != day { edited = false }
        draftDay = day
        if !edited { draft = store.plans[day] ?? fallback() }
        if store.plans[day] == nil { Task { await store.refresh("plan", day: day) } }
    }

    /// Without the plan's answer, today's tasks at their targets.
    private func fallback() -> DayPlan? {
        guard day == store.today, !model.tasks.isEmpty else { return nil }
        return DayPlan(day: day, dead: model.earn?.dead ?? false, confirmed: model.earn?.confirmed,
                       items: model.tasks.map { task in
                           let known = store.tasks.first { $0.id == task.id }
                           return PlanItem(taskId: task.id, title: task.title, minutes: task.target ?? 30,
                                           minMinutes: known.map { Double($0.minMinutes) }, maxMinutes: known.map { Double($0.maxMinutes) })
                       })
    }

    private var active: [WorkTask] { store.tasks.filter { !$0.archived && $0.id > 0 } }

    @ViewBuilder
    private var content: some View {
        if store.loaded.contains("tasks") && active.isEmpty {
            Section {
                VStack(spacing: 10) {
                    Image(systemName: "checklist").font(.largeTitle).foregroundStyle(.secondary)
                    Text("No tasks yet").font(.headline)
                    Text("A plan is made of your tasks. Add them first.").foregroundStyle(.secondary)
                    Button("Go to Tasks") { nav.place = .tasks }.buttonStyle(.borderedProminent)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 24)
            }
        } else if let binding = Binding($draft) {
            Section {
                Toggle(isOn: Binding(get: { binding.wrappedValue.dead }, set: { binding.wrappedValue.dead = $0; edited = true })) {
                    Text("Recovery day")
                    Text("Tasks at their minimum; calm things unlock short grayscale windows")
                }
            }
            Section("Tasks") {
                if binding.wrappedValue.items.isEmpty {
                    Text("No tasks in this day's plan yet.").foregroundStyle(.secondary)
                }
                ForEach(binding.items) { $item in
                    PlanItemRow(item: $item, dead: binding.wrappedValue.dead, task: store.tasks.first { $0.id == item.taskId }) {
                        binding.wrappedValue.items.removeAll { $0.taskId == item.taskId }
                        edited = true
                    } changed: { edited = true }
                }
                let missing = active.filter { task in !binding.wrappedValue.items.contains { $0.taskId == task.id } }
                if !missing.isEmpty {
                    Menu("Add a task") {
                        ForEach(missing) { task in
                            Button(task.title) {
                                binding.wrappedValue.items.append(PlanItem(taskId: task.id, title: task.title, minutes: Double(task.defaultMinutes > 0 ? task.defaultMinutes : 30),
                                                                           minMinutes: Double(task.minMinutes), maxMinutes: Double(task.maxMinutes)))
                                edited = true
                            }
                        }
                    }
                    .fixedSize()
                }
            }
            Section {
                HStack {
                    if binding.wrappedValue.confirmed == true && !edited {
                        Label("Confirmed", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
                    }
                    Spacer()
                    Button(day == store.today ? "Confirm plan" : "Save plan") {
                        store.savePlan(binding.wrappedValue, day: day, confirm: day == store.today)
                        edited = false
                        draft = store.plans[day]
                    }
                    .buttonStyle(.borderedProminent)
                    .keyboardShortcut(.defaultAction)
                }
            }
        } else {
            Section("Tasks") { PlaceholderRows() }
        }
    }
}

struct PlanItemRow: View {
    @Binding var item: PlanItem
    let dead: Bool
    let task: WorkTask?
    let remove: () -> Void
    let changed: () -> Void

    var body: some View {
        let low = item.minMinutes ?? task.map { Double($0.minMinutes) }
        let high = item.maxMinutes ?? task.map { Double($0.maxMinutes) }.flatMap { $0 > 0 ? $0 : nil }
        let range = Rules.planRange(min: low, max: high, usual: task.map { Double($0.defaultMinutes) }, dead: dead)
        HStack(spacing: 12) {
            Text(item.title ?? task?.title ?? "Task \(item.taskId)").frame(width: 150, alignment: .leading).lineLimit(1)
            if dead {
                Spacer()
                Text("\(Int(low ?? item.minutes)) min").monospacedDigit().foregroundStyle(.secondary)
            } else {
                Slider(value: Binding(get: { min(max(item.minutes, range.lowerBound), range.upperBound) },
                                      set: { item.minutes = ($0 / 5).rounded() * 5; changed() }),
                       in: range)
                Text("\(Int(item.minutes)) min").monospacedDigit().foregroundStyle(.secondary).frame(width: 60, alignment: .trailing)
            }
            Button(action: remove) { Image(systemName: "minus.circle") }
                .buttonStyle(.borderless)
                .help("Take it out of this day's plan")
        }
    }
}
