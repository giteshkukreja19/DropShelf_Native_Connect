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

// Small snapshots avoid a task hop. Larger history responses decode outside the UI actor.
// Only immutable Sendable values cross the actor boundary. The caller revalidates
// the attachment and active selector before applying any decoded status.
enum StatusDecodePolicy {
    static let backgroundThreshold = 64 * 1024
    static func usesBackground(_ byteCount: Int) -> Bool { byteCount >= backgroundThreshold }
    @MainActor static func decode<T: Decodable & Sendable>(_ type: T.Type, from data: Data) async throws -> T {
        try Task.checkCancellation()
        if !usesBackground(data.count) { return try JSONDecoder().decode(type, from:data) }
        let worker = Task.detached(priority:.userInitiated) { try JSONDecoder().decode(type, from:data) }
        let result = try await withTaskCancellationHandler(operation: { try await worker.value }, onCancel: { worker.cancel() })
        try Task.checkCancellation()
        return result
    }
}
