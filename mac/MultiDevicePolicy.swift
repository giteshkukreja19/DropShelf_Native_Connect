import Foundation

// Explicit file recipients only. Never derive recipients from the clipboard target.
enum MultiDevicePolicy {
    static let maxRecipients = 8
    static let maxFiles = 100
    static func canSelect(trusted: Bool, connected: Bool, paused: Bool) -> Bool {
        trusted && connected && !paused
    }
    static func validSelection(_ ids: Set<String>, eligible: Set<String>, fileCount: Int) -> Bool {
        !ids.isEmpty && ids.count <= maxRecipients && ids.isSubset(of: eligible) && (1...maxFiles).contains(fileCount)
    }
    static func result(confirmed: Int, total: Int) -> String {
        "Queued for \(confirmed) of \(total) devices. " + (confirmed == total ? "Awaiting delivery." : "Check results and outgoing history before retrying.")
    }
}
