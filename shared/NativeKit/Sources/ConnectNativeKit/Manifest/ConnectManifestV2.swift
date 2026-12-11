import Foundation

/// Presentation only. Call after authenticating the package and matching the running
/// engine manifest against the signed manifest. No endpoint or executable is read from JSON.
public struct ConnectManifestV2 {
    public enum Capability: String, CaseIterable {
        case deviceBattery, notificationCounts, multiRecipient, remoteFiles
        case clipboardHistory, linkHandoff, transferActivity, transferCancellation, receiveStorage
        public var requiredAPI: String? {
            switch self {
            case .deviceBattery, .notificationCounts: return "deviceTelemetryAPI"
            case .remoteFiles: return "remoteFilesAPI"
            case .transferCancellation: return "transferCancelAPI"
            case .receiveStorage: return "receiveStorageAPI"
            default: return nil
            }
        }
    }
    public struct Panel {
        public let id: String
        public let capability: Capability
        public let label: String
    }
    public let layout: ConnectManifest
    public let panels: [String: Panel]
    public func visiblePanel(_ id: String, registered: Set<Capability>, engineAPIs: [String: Int]) -> Panel? {
        guard let panel = panels[id], registered.contains(panel.capability) else { return nil }
        if let api = panel.capability.requiredAPI, (engineAPIs[api] ?? 0) < 1 { return nil }
        return panel
    }
    public enum Invalid: Error { case unsupported }
    /// nil = old verified engine, or no extension. Malformed extensions throw, not silently execute.
    /// layout's capability rows are placeholder text ONLY: render them exclusively through panels.
    public static func validated(_ data: Data, expectedVersion: String) throws -> Self? {
        guard data.count <= 65_536 else { throw Invalid.unsupported }
        _ = try ConnectManifest.validated(data, expectedVersion: expectedVersion)
        guard let outer = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw Invalid.unsupported }
        guard let extensionValue = outer["uiV2"] else { return nil }
        guard var manifest = extensionValue as? [String: Any],
              Set(manifest.keys) == ["schema","engineVersion","sections","pages","shelfActions"],
              let schema = manifest["schema"] as? NSNumber, String(cString: schema.objCType) != "c",
              schema.doubleValue == 2, manifest["engineVersion"] as? String == expectedVersion,
              var sections = manifest["sections"] as? [[String: Any]] else { throw Invalid.unsupported }
        var panels: [String: Panel] = [:]
        var used = Set<Capability>()
        let exactEngineActions: Set<String> = ["engine.checkHealth","engine.clearHistory","engine.clearLogs"]
        for i in sections.indices {
            guard Set(sections[i].keys) == ["id","title","controls"], var controls = sections[i]["controls"] as? [[String: Any]] else { throw Invalid.unsupported }
            for j in controls.indices {
                let c = controls[j]
                guard let kind = c["kind"] as? String else { throw Invalid.unsupported }
                let common: Set<String> = ["id","kind","label"]
                switch kind {
                case "capability":
                    guard Set(c.keys) == common.union(["capability"]), let id = c["id"] as? String, let label = c["label"] as? String,
                          let key = c["capability"] as? String, let cap = Capability(rawValue:key), used.insert(cap).inserted, panels[id] == nil else { throw Invalid.unsupported }
                    panels[id] = Panel(id:id, capability:cap, label:label)
                    // Legacy validator validates all IDs, labels, page links and limits.
                    controls[j] = ["id":id,"kind":"text","label":label]
                case "text": guard Set(c.keys) == common else { throw Invalid.unsupported }
                case "toggle": guard Set(c.keys) == common.union(["binding"]) else { throw Invalid.unsupported }
                case "slot": guard Set(c.keys) == common.union(["slot"]) else { throw Invalid.unsupported }
                case "button":
                    guard Set(c.keys).isSubset(of:common.union(["action","confirmation"])), let action = c["action"] as? String,
                          ConnectManifest.hostActions.contains(action) || exactEngineActions.contains(action) else { throw Invalid.unsupported }
                default: throw Invalid.unsupported
                }
            }
            sections[i]["controls"] = controls
        }
        guard let pages = manifest["pages"] as? [[String:Any]], pages.allSatisfy({Set($0.keys) == ["id","title","sectionIDs"]}),
              let actions = manifest["shelfActions"] as? [[String:Any]], actions.allSatisfy({Set($0.keys) == ["id","label","action"]}) else { throw Invalid.unsupported }
        manifest["sections"] = sections; manifest["schema"] = 1
        let normalized = try JSONSerialization.data(withJSONObject:manifest)
        let layout = try ConnectManifest.validated(normalized,expectedVersion:expectedVersion)
        return Self(layout:layout,panels:panels)
    }
}
