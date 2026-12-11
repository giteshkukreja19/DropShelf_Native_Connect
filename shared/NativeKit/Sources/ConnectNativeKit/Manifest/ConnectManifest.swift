import Foundation
import CoreFoundation

/// Compile into the signed host once. Future component data never loads executable UI code.
public struct ConnectManifest: Decodable {
    public struct Section: Decodable, Identifiable {
        public let id: String, title: String
        public let controls: [Control]
        public let tab: String?
        public var containsPairing: Bool { controls.contains { $0.slot == "pairing" } }
        public var presentationTab: ConnectTab {
            if let tab, let explicit = ConnectTab(rawValue: tab) { return explicit }
            if containsPairing || id == "network" || id == "devices" || controls.contains(where: { $0.slot == "devices" || $0.slot == "directNetwork" || $0.binding == "manualPause" }) { return .devices }
            if id == "history" || controls.contains(where: { $0.slot == "receivedHistory" }) { return .history }
            if id == "diagnostics" || id == "logs" || controls.contains(where: { $0.slot == "diagnostics" }) { return .logs }
            return .sharing
        }
    }
    public struct Control: Decodable, Identifiable {
        public let id: String, kind: String, label: String
        public let binding: String?, action: String?, slot: String?, confirmation: Bool?
    }
    public struct ShelfAction: Decodable, Identifiable {
        public let id: String, label: String, action: String
    }
    public struct Page: Decodable, Identifiable { public let id: String, title: String; public let sectionIDs: [String] }
    public let pages: [Page]?
    public var resolvedPages: [Page] {
        if let pages { return pages }
        return sections.map { Page(id: $0.id, title: $0.title, sectionIDs: [$0.id]) }
    }
    public func sections(in page: Page) -> [Section] {
        page.sectionIDs.compactMap { id in sections.first { $0.id == id } }
    }
    public func allowsEngineAction(_ action: String) -> Bool {
        action.hasPrefix("engine.") && sections.contains { section in
            section.controls.contains { $0.kind == "button" && $0.action == action && $0.confirmation == true }
        }
    }
    public let schema: Int, engineVersion: String
    public let sections: [Section], shelfActions: [ShelfAction]
    public static let bindings: Set<String> = ["autoJoin", "autoReturn", "manualPause", "autoCopy", "autoSend"]
    public static let slots: Set<String> = ["pairing", "directNetwork", "devices", "sendShelf", "receivedHistory", "diagnostics"]
    public static let hostActions: Set<String> = ["host.wifiAccess", "host.sendClipboard", "host.receivedFolder", "host.openLogs"]
    public enum Invalid: Error { case unsupported }
    // Schema 1 stays the rendered contract. Schema 2 is an additive, signed
    // declaration; capability controls never dispatch actions in this host.
    private static let knownV2Capabilities: Set<String> = [
        "deviceBattery", "notificationCounts", "multiRecipient", "remoteFiles",
        "clipboardHistory", "linkHandoff", "transferActivity", "transferCancellation", "receiveStorage"
    ]
    private static func validateWireLayout(_ data: Data, expectedVersion: String) throws {
        let object = try ConnectStrictJSON.object(data)
        let top: Set<String> = ["schema", "engineVersion", "sections", "shelfActions", "pages"]
        let required: Set<String> = ["schema", "engineVersion", "sections", "shelfActions"]
        let controlKeys: Set<String> = ["id", "kind", "label", "binding", "action", "slot", "confirmation"]
        func validID(_ value: String) -> Bool {
            value.utf8.count <= 80 && value.range(of: "^[A-Za-z][A-Za-z0-9_.-]*$", options: .regularExpression) != nil
        }
        func validLabel(_ value: String) -> Bool {
            !value.isEmpty && value.utf8.count <= 500 && !value.unicodeScalars.contains { CharacterSet.controlCharacters.contains($0) }
        }
        func equal(_ a: Any, _ b: Any) -> Bool {
            // Compare canonical JSON bytes, not NSNumber equality (true != 1).
            guard let x = try? JSONSerialization.data(withJSONObject: a, options: [.sortedKeys, .fragmentsAllowed]),
                  let y = try? JSONSerialization.data(withJSONObject: b, options: [.sortedKeys, .fragmentsAllowed]) else { return false }
            return x == y
        }
        func sections(_ obj: [String: Any]) throws -> [[String: Any]] {
            guard let sections = obj["sections"] as? [[String: Any]], sections.count <= 16,
                  let actions = obj["shelfActions"] as? [[String: Any]], actions.count <= 12,
                  actions.allSatisfy({ Set($0.keys) == Set(["id", "label", "action"]) }) else { throw Invalid.unsupported }
            if obj.keys.contains("pages") {
                guard let pages = obj["pages"] as? [[String: Any]], pages.count <= 16,
                      pages.allSatisfy({ Set($0.keys) == Set(["id", "title", "sectionIDs"]) }) else { throw Invalid.unsupported }
            }
            for section in sections {
                guard Set(section.keys).isSubset(of: ["id", "title", "controls", "tab"]),
                      let controls = section["controls"] as? [[String: Any]], controls.count <= 32 else { throw Invalid.unsupported }
            }
            return sections
        }
        guard required.isSubset(of: Set(object.keys)), Set(object.keys).isSubset(of: top.union(["uiV2"])),
              ConnectStrictJSON.one(object["schema"]), object["engineVersion"] as? String == expectedVersion else { throw Invalid.unsupported }
        let legacy = try sections(object)
        for section in legacy {
            guard let controls = section["controls"] as? [[String: Any]],
                  controls.allSatisfy({ Set($0.keys).isSubset(of: controlKeys) }) else { throw Invalid.unsupported }
        }
        guard object.keys.contains("uiV2") else { return }
        // This contract was reviewed against the signed 0.47.0 manifest. Unknown
        // schema/capability extensions fail closed instead of being silently ignored.
        guard let v2 = object["uiV2"] as? [String: Any], required.isSubset(of: Set(v2.keys)),
              Set(v2.keys).isSubset(of: top), ConnectStrictJSON.integer(v2["schema"], equals: 2),
              v2["engineVersion"] as? String == expectedVersion else { throw Invalid.unsupported }
        let extended = try sections(v2)
        guard extended.count == legacy.count,
              equal(v2["shelfActions"]!, object["shelfActions"]!),
              equal(v2["pages"] ?? NSNull(), object["pages"] ?? NSNull()) else { throw Invalid.unsupported }
        var ids = Set<String>()
        for section in legacy {
            if let id = section["id"] as? String { ids.insert(id) }
            for control in (section["controls"] as? [[String: Any]] ?? []) {
                if let id = control["id"] as? String { ids.insert(id) }
            }
        }
        for entry in (object["shelfActions"] as? [[String: Any]] ?? []) + (object["pages"] as? [[String: Any]] ?? []) {
            if let id = entry["id"] as? String { ids.insert(id) }
        }
        var capabilities = Set<String>()
        for (base, section) in zip(legacy, extended) {
            guard let id = section["id"] as? String, id == base["id"] as? String,
                  let title = section["title"] as? String, validLabel(title),
                  equal(section["tab"] ?? NSNull(), base["tab"] ?? NSNull()),
                  let controls = section["controls"] as? [[String: Any]],
                  let baseControls = base["controls"] as? [[String: Any]] else { throw Invalid.unsupported }
            var projected: [[String: Any]] = []
            for control in controls {
                if control["kind"] as? String == "capability" {
                    guard Set(control.keys) == Set(["id", "kind", "label", "capability"]),
                          let id = control["id"] as? String, validID(id), ids.insert(id).inserted,
                          let label = control["label"] as? String, validLabel(label),
                          let capability = control["capability"] as? String, knownV2Capabilities.contains(capability),
                          capabilities.insert(capability).inserted else { throw Invalid.unsupported }
                } else {
                    guard Set(control.keys).isSubset(of: controlKeys) else { throw Invalid.unsupported }
                    projected.append(control)
                }
            }
            guard equal(projected, baseControls) else { throw Invalid.unsupported }
        }
    }
    public static func validated(_ data: Data, expectedVersion: String) throws -> Self {
        guard data.count <= 65_536 else { throw Invalid.unsupported }
        try validateWireLayout(data, expectedVersion: expectedVersion)
        let m = try JSONDecoder().decode(Self.self, from: data)
        func validID(_ x: String) -> Bool { !x.isEmpty && x.utf8.count <= 80 && x.range(of: "^[A-Za-z][A-Za-z0-9_.-]*$", options: .regularExpression) != nil }
        func validLabel(_ x: String) -> Bool { !x.isEmpty && x.utf8.count <= 500 && !x.unicodeScalars.contains { CharacterSet.controlCharacters.contains($0) } }
        guard m.schema == 1, m.engineVersion == expectedVersion,
              m.sections.count <= 16, m.shelfActions.count <= 12 else { throw Invalid.unsupported }
        var ids = Set<String>()
        for section in m.sections {
            guard validID(section.id), validLabel(section.title), ids.insert(section.id).inserted, section.controls.count <= 32, section.tab.map({ ConnectTab(rawValue: $0) != nil }) ?? true else { throw Invalid.unsupported }
            for c in section.controls {
                guard validID(c.id), validLabel(c.label), ids.insert(c.id).inserted else { throw Invalid.unsupported }
                switch c.kind {
                case "text": guard c.slot == nil, c.binding == nil, c.action == nil else { throw Invalid.unsupported }
                case "slot": guard let slot = c.slot, slots.contains(slot), c.binding == nil, c.action == nil else { throw Invalid.unsupported }
                case "toggle": guard let b = c.binding, bindings.contains(b), c.slot == nil, c.action == nil else { throw Invalid.unsupported }
                case "button":
                    guard let a = c.action, validID(a), c.slot == nil, c.binding == nil,
                          hostActions.contains(a) || (a.hasPrefix("engine.") && c.confirmation == true) else { throw Invalid.unsupported }
                default: throw Invalid.unsupported
                }
            }
        }
        for action in m.shelfActions {
            guard validID(action.id), ids.insert(action.id).inserted, validLabel(action.label), action.action == "host.sendShelfSelection" else { throw Invalid.unsupported }
        }
        if let pages = m.pages {
            guard !pages.isEmpty, pages.count <= 16 else { throw Invalid.unsupported }
            let known = Set(m.sections.map(\.id))
            var covered = Set<String>()
            for page in pages {
                guard validID(page.id), validLabel(page.title), ids.insert(page.id).inserted,
                      !page.sectionIDs.isEmpty, page.sectionIDs.count <= 16 else { throw Invalid.unsupported }
                for id in page.sectionIDs {
                    guard known.contains(id), covered.insert(id).inserted else { throw Invalid.unsupported }
                }
            }
            guard covered == known else { throw Invalid.unsupported }
        }
        return m
    }
}

public enum ConnectTab: String, CaseIterable {
    case devices, sharing, history, logs
    public var title: String { rawValue.capitalized }
}


struct ConnectUpdateError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
    init(_ message: String) { self.message = message }
}

// Foundation's JSON decoder accepts duplicate keys. Check decoded keys at each
// object level before handing bytes to the native manifest decoder.
struct ConnectStrictJSON {
    private var bytes:[UInt8]; private var i=0; private var integersOnly=true
    static func object(_ data:Data) throws -> [String:Any] {
        guard String(data:data,encoding:.utf8) != nil else { throw ConnectUpdateError("Invalid UTF-8.") }
        var p=Self(bytes:Array(data));try p.value(0);p.ws()
        guard p.i==p.bytes.count,let obj=try JSONSerialization.jsonObject(with:data) as? [String:Any] else { throw ConnectUpdateError("Invalid JSON object.") }
        return obj
    }
    private func fail() -> ConnectUpdateError { ConnectUpdateError("Invalid or duplicate JSON key.") }
    private mutating func ws() { while i<bytes.count && [9,10,13,32].contains(bytes[i]) { i+=1 } }
    private mutating func take(_ c:UInt8) -> Bool { ws();guard i<bytes.count,bytes[i]==c else {return false};i+=1;return true }
    private mutating func string() throws -> String {
        ws();let start=i;guard take(34) else {throw fail()}
        while i<bytes.count { let c=bytes[i];i+=1;if c==34 { guard let value=try JSONSerialization.jsonObject(with:Data(bytes[start..<i]),options:.fragmentsAllowed) as? String else {throw fail()};return value };if c==92 {guard i<bytes.count else {throw fail()};i+=1} }
        throw fail()
    }
    private mutating func value(_ depth:Int) throws {
        guard depth<48 else {throw fail()};ws();guard i<bytes.count else {throw fail()}
        if take(123) { var seen=Set<String>();if take(125) {return};repeat {let key=try string();guard seen.insert(key).inserted,take(58) else {throw fail()};try value(depth+1)} while take(44);guard take(125) else {throw fail()} }
        else if take(91) {if take(93) {return};repeat {try value(depth+1)} while take(44);guard take(93) else {throw fail()} }
        else if bytes[i]==34 {_=try string()}
        else {let start=i;while i<bytes.count && ![9,10,13,32,44,93,125].contains(bytes[i]) {i+=1};guard start<i else {throw fail()};let token=Data(bytes[start..<i]);if integersOnly, let t=String(data:token,encoding:.utf8), t.first?.isNumber == true || t.first == "-", t.contains(".") || t.contains("e") || t.contains("E") {throw fail()};_=try JSONSerialization.jsonObject(with:token,options:.fragmentsAllowed)}
    }
    static func one(_ value:Any?) -> Bool { integer(value, equals: 1) }
    static func integer(_ value:Any?, equals expected:Int) -> Bool {
        guard let n=value as? NSNumber,CFGetTypeID(n) != CFBooleanGetTypeID(),["c","s","i","l","q","C","S","I","L","Q"].contains(String(cString:n.objCType)) else { return false }
        return n.compare(NSNumber(value: expected)) == .orderedSame
    }
}
