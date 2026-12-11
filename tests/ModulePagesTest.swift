import Foundation
@main struct ModulePagesTest {
    static func main() throws {
        let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
        let expectedVersion = CommandLine.arguments.count > 2 ? CommandLine.arguments[2] : "0.43.0"
        var raw = try JSONSerialization.jsonObject(with: data) as! [String: Any]
        raw.removeValue(forKey: "pages")
        let legacy = try ConnectManifest.validated(JSONSerialization.data(withJSONObject: raw), expectedVersion: expectedVersion)
        precondition(legacy.resolvedPages.count == legacy.sections.count)
        precondition(legacy.allowsEngineAction("engine.checkHealth"))
        precondition(!legacy.allowsEngineAction("engine.unknown"))
        precondition(!legacy.allowsEngineAction("host.openLogs"))
        let page: [String: Any] = ["id":"pageAll", "title":"All controls", "sectionIDs":legacy.sections.map(\.id)]
        raw["pages"] = [page]
        let grouped = try ConnectManifest.validated(JSONSerialization.data(withJSONObject: raw), expectedVersion: expectedVersion)
        precondition(grouped.resolvedPages.count == 1)
        precondition(grouped.sections(in: grouped.resolvedPages[0]).map(\.id) == legacy.sections.map(\.id))
        func reject(_ pages: Any) throws {
            raw["pages"] = pages
            let bytes = try JSONSerialization.data(withJSONObject: raw)
            do { _ = try ConnectManifest.validated(bytes, expectedVersion: expectedVersion); fatalError("invalid page accepted") } catch { }
        }
        try reject([] as [[String: Any]])
        try reject([["id":"pageAll", "title":"All", "sectionIDs":["unknown"]]])
        try reject([["id":"pageAll", "title":"All", "sectionIDs":[legacy.sections[0].id]]])
        try reject([page, ["id":"pageOther", "title":"Other", "sectionIDs":[legacy.sections[0].id]]])
        try reject([["id":legacy.sections[0].id,"title":"All","sectionIDs":legacy.sections.map(\.id)]])
        try reject([["id":"pageAll","title":"All","sectionIDs":legacy.sections.map(\.id)+[legacy.sections[0].id]]])
        print("Module pages, action registry and legacy compatibility passed")
    }
}
