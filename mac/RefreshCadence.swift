import Foundation
// Pure policy: the running app still checks for transfers, and active clipboard
// or Wi-Fi handoffs keep the original one-second cadence.
enum RefreshCadence {
    static func interval(active: Bool, windowOpen: Bool, paused: Bool, clipboardEnabled: Bool) -> TimeInterval {
        if active || windowOpen || (!paused && clipboardEnabled) { return 1 }
        return paused ? 4 : 3
    }
}

// MainActor-owned gate: skip overlapping maintenance ticks, not status refreshes.
struct MaintenanceTickGate {
    private(set) var busy = false
    mutating func begin() -> Bool {
        guard !busy else { return false }; busy = true; return true
    }
    mutating func end() { busy = false }
}
