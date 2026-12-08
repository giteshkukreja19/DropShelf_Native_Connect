import Foundation
@main struct ManifestTest {
    static func main() throws {
        let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
        let expectedVersion = CommandLine.arguments.count > 2 ? CommandLine.arguments[2] : "0.43.0"
        let m = try ConnectManifest.validated(data, expectedVersion: expectedVersion)
        precondition(m.sections.count == 7 && m.shelfActions.count == 1)
        precondition(m.sections.flatMap { $0.controls }.contains { $0.action == "engine.checkHealth" && $0.confirmation == true })
        func reject(_ data: Data, _ version: String) {
            do { _ = try ConnectManifest.validated(data, expectedVersion: version); fatalError("invalid manifest accepted") } catch { }
        }
        reject(data, "0.39.0")
        let raw = String(decoding: data, as: UTF8.self)
        reject(Data(raw.replacingOccurrences(of: "host.openLogs", with: "host.runShell").utf8), expectedVersion)
        reject(Data(raw.replacingOccurrences(of: "\"confirmation\": true", with: "\"confirmation\": false").utf8), expectedVersion)
        reject(Data(raw.replacingOccurrences(of: "\"schema\": 1", with: "\"schema\": 2").utf8), expectedVersion)
        reject(Data(raw.replacingOccurrences(of: "\"id\": \"openLogs\"", with: "\"id\": \"clearLogs\"").utf8), expectedVersion)
        print("Manifest validation passed")
    }
}
