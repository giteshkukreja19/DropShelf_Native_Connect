import Foundation
struct ConnectStorageSample: Decodable, Equatable, Sendable {
    let availableBytes: Int64
    let totalBytes: Int64
    var valid: Bool { availableBytes >= 0 && totalBytes > 0 && availableBytes <= totalBytes }
}
struct ConnectDevicePermissions: Codable, Equatable, Sendable {
    var receiveFiles: Bool
    var sendFiles: Bool
    var clipboard: Bool
    var deviceStatus: Bool
    var remoteFiles: Bool
    var wire: [String: Bool] { ["receiveFiles":receiveFiles,"sendFiles":sendFiles,"clipboard":clipboard,"deviceStatus":deviceStatus,"remoteFiles":remoteFiles] }
}
enum ConnectTransferControl {
    static func body(device: String, batch: String, direction: String, paused: Bool) -> [String: String]? {
        let valid: (String) -> Bool = { $0.utf8.count == 32 && $0.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) } }
        guard valid(device), valid(batch), ["incoming","outgoing"].contains(direction) else { return nil }
        return ["device":device,"batch":batch,"direction":direction,"action":paused ? "resume" : "pause"]
    }
}
