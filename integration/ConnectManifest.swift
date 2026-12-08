import Foundation

/// Compile into the signed host once. Future component data never loads executable UI code.
public struct ConnectManifest: Decodable {
    public struct Section: Decodable, Identifiable {
        public let id: String, title: String
        public let controls: [Control]
    }
    public struct Control: Decodable, Identifiable {
        public let id: String, kind: String, label: String
        public let binding: String?, action: String?, slot: String?, confirmation: Bool?
    }
    public struct ShelfAction: Decodable, Identifiable {
        public let id: String, label: String, action: String
    }
    public struct Page: Decodable, Identifiable {
        public let id: String, title: String, sectionIDs: [String]
    }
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
    public static func validated(_ data: Data, expectedVersion: String) throws -> Self {
        guard data.count <= 65_536 else { throw Invalid.unsupported }
        let m = try JSONDecoder().decode(Self.self, from: data)
        func validID(_ x: String) -> Bool { !x.isEmpty && x.utf8.count <= 80 && x.range(of: "^[A-Za-z][A-Za-z0-9_.-]*$", options: .regularExpression) != nil }
        func validLabel(_ x: String) -> Bool { !x.isEmpty && x.utf8.count <= 500 && !x.unicodeScalars.contains { CharacterSet.controlCharacters.contains($0) } }
        guard m.schema == 1, m.engineVersion == expectedVersion,
              !m.sections.isEmpty, m.sections.count <= 16, m.shelfActions.count <= 12 else { throw Invalid.unsupported }
        var ids = Set<String>()
        for section in m.sections {
            guard validID(section.id), validLabel(section.title), ids.insert(section.id).inserted, section.controls.count <= 32 else { throw Invalid.unsupported }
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
            var covered = Set<String>()
            let known = Set(m.sections.map { $0.id })
            for page in pages {
                guard validID(page.id), validLabel(page.title), ids.insert(page.id).inserted,
                      !page.sectionIDs.isEmpty, page.sectionIDs.count <= 16 else { throw Invalid.unsupported }
                for sectionID in page.sectionIDs {
                    guard known.contains(sectionID), covered.insert(sectionID).inserted else { throw Invalid.unsupported }
                }
            }
            guard covered == known else { throw Invalid.unsupported }
        }
        return m
    }
}
