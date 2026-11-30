import AppKit
import SwiftUI
import TelemetryCore

/// The places of the main window, the same as the phone's.
enum Place: String, CaseIterable, Identifiable, Hashable {
    case today, plan, tasks, habits, activity, settings, setup
    var id: String { rawValue }

    var title: String {
        switch self {
        case .today: return "Today"
        case .plan: return "Plan"
        case .tasks: return "Tasks and goals"
        case .habits: return "Habits"
        case .activity: return "Activity"
        case .settings: return "Settings"
        case .setup: return "Setup"
        }
    }

    var symbol: String {
        switch self {
        case .today: return "sun.max"
        case .plan: return "calendar"
        case .tasks: return "checklist"
        case .habits: return "square.grid.3x3"
        case .activity: return "chart.bar"
        case .settings: return "gearshape"
        case .setup: return "wand.and.stars"
        }
    }
}

enum SettingsTab: String, CaseIterable, Identifiable {
    case distractions = "Distractions", times = "Times", labels = "Labels", browser = "Browser", devices = "Devices", focus = "Focus", about = "About"
    var id: String { rawValue }
}

/// Where the window is: the place, and the day on dated places.
@MainActor
final class Navigation: ObservableObject {
    @Published var place: Place = .today
    @Published var planDay: String?
    @Published var activityDay: String?
    @Published var settingsTab: SettingsTab = .distractions
    @Published var setupStep = 0
    @Published var editingTasks = false
    @Published var editingHabits = false
}

/// The main window: a sidebar of places and the place's page.
struct MainView: View {
    @ObservedObject var model: AppModel
    @ObservedObject var store: DataStore
    @ObservedObject var nav: Navigation
    /// Drawn offscreen (--render): the glass sidebar is drawn as a plain list.
    var flat = false

    init(model: AppModel, flat: Bool = false) {
        self.model = model
        store = model.store
        nav = model.navigation
        self.flat = flat
    }

    var body: some View {
        Group {
            if flat {
                HStack(spacing: 0) {
                    sidebar.frame(width: 200).background(Color(nsColor: .windowBackgroundColor))
                    Divider()
                    NavigationStack { detail }
                }
            } else {
                NavigationSplitView {
                    sidebar.navigationSplitViewColumnWidth(min: 170, ideal: 190, max: 240)
                } detail: {
                    detail
                }
            }
        }
        .overlay(alignment: .bottom) { Toast(text: store.toast) }
        .task { await store.refreshAll() }
    }

    private var sidebar: some View {
        List(selection: Binding(get: { nav.place }, set: { if let place = $0 { nav.place = place } })) {
            ForEach(Place.allCases) { place in
                Label(place.title, systemImage: place.symbol).tag(place)
            }
        }
        .listStyle(.sidebar)
    }

    @ViewBuilder
    private var detail: some View {
        switch nav.place {
        case .today: TodayPage(model: model, store: store)
        case .plan: PlanPage(model: model, store: store, nav: nav)
        case .tasks: TasksPage(store: store, nav: nav)
        case .habits: HabitsPage(store: store, nav: nav)
        case .activity: ActivityPage(model: model, store: store, nav: nav)
        case .settings: SettingsPage(model: model, store: store, nav: nav)
        case .setup: SetupFlow(model: model, store: store, nav: nav)
        }
    }
}

/// A quiet line over the bottom of the window for a few seconds; the
/// layout never moves.
struct Toast: View {
    let text: String?
    var body: some View {
        if let text {
            Text(text)
                .font(.callout)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(.regularMaterial, in: Capsule())
                .padding(.bottom, 16)
                .transition(.opacity)
        }
    }
}

/// The same ‹ day › control on every dated page: the arrows move a day,
/// the title goes back to today. ⌘[ and ⌘] move too.
struct DaySwitcher: View {
    @Binding var day: String
    let today: String
    var earliest: String?
    var latest: String?

    var body: some View {
        HStack(spacing: 2) {
            Button { move(-1) } label: { Image(systemName: "chevron.left") }
                .disabled(earliest.map { day <= $0 } ?? false)
                .keyboardShortcut("[", modifiers: .command)
                .help("Day before")
            Button(Days.title(day, today: today)) { day = today }
                .frame(minWidth: 110)
                .help("Back to today")
            Button { move(1) } label: { Image(systemName: "chevron.right") }
                .disabled(latest.map { day >= $0 } ?? false)
                .keyboardShortcut("]", modifiers: .command)
                .help("Day after")
        }
        .buttonStyle(.borderless)
    }

    private func move(_ by: Int) { day = Days.shift(day, by: by) }
}

/// A day page also moves with a horizontal swipe on the trackpad.
struct SwipeDays: ViewModifier {
    let move: (Int) -> Void
    func body(content: Content) -> some View {
        content.gesture(DragGesture(minimumDistance: 40).onEnded { value in
            guard abs(value.translation.width) > abs(value.translation.height) * 2 else { return }
            move(value.translation.width < 0 ? 1 : -1)
        })
    }
}

/// Rows drawn in the real layout while a part has never been read, instead
/// of loading text.
struct PlaceholderRows: View {
    var count = 3
    var body: some View {
        ForEach(0..<count, id: \.self) { _ in
            Text("Placeholder row of some length").redacted(reason: .placeholder)
        }
    }
}

/// Three dots for a task's levels, in system colours.
struct Levels: View {
    let level: Int
    var body: some View {
        HStack(spacing: 3) {
            ForEach(0..<3, id: \.self) { index in
                Image(systemName: index < level ? "circle.fill" : "circle")
                    .font(.system(size: 7))
                    .foregroundStyle(index < level ? AnyShapeStyle(.green) : AnyShapeStyle(.tertiary))
            }
        }
        .accessibilityLabel("Level \(level) of 3")
    }
}

/// A suggestion: offered with a dashed outline, added only when tapped.
struct SuggestionButton: View {
    let title: String
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Label(title, systemImage: "plus")
                .font(.callout)
                .padding(.horizontal, 8)
                .padding(.vertical, 3)
                .overlay(RoundedRectangle(cornerRadius: 6).strokeBorder(style: StrokeStyle(lineWidth: 1, dash: [3, 3])).foregroundStyle(.tertiary))
        }
        .buttonStyle(.plain)
        .foregroundStyle(.secondary)
    }
}

/// Weekday toggles in the week's order; empty means every day.
struct WeekdayPicker: View {
    @Binding var days: [Int]
    var body: some View {
        HStack(spacing: 4) {
            ForEach(Weekdays.ordered(), id: \.self) { weekday in
                Toggle(String(Weekdays.short(weekday).prefix(2)), isOn: Binding(
                    get: { days.isEmpty || days.contains(weekday) },
                    set: { on in
                        var set = Set(days.isEmpty ? Array(0..<7) : days)
                        if on { set.insert(weekday) } else { set.remove(weekday) }
                        days = set.count == 7 ? [] : set.sorted()
                    }))
                    .toggleStyle(.button)
                    .controlSize(.small)
            }
        }
    }
}
