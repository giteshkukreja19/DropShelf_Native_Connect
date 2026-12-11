import Foundation

// Local, opt-in, RAM-only history. Never captures background clipboard events.
struct ClipboardHistory {
    static let limit = 20
    static let maxBytes = 16 * 1024
    private(set) var entries: [String] = []
    private var scope = ""
    mutating func select(_ identity: String) {
        if identity != scope { entries.removeAll(); scope = identity }
    }
    mutating func clear() { entries.removeAll() }
    @discardableResult mutating func save(_ text: String, scope identity: String) -> Bool {
        select(identity)
        guard !identity.isEmpty, Self.eligible(text) else { return false }
        entries.removeAll { $0 == text }; entries.insert(text, at: 0)
        if entries.count > Self.limit { entries.removeLast(entries.count - Self.limit) }
        return true
    }
    static func eligible(_ text: String) -> Bool {
        !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && text.utf8.count <= maxBytes && !ClipboardPrivacy.sensitive(text)
    }
    static func link(_ text: String) -> URL? {
        let s = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard s.utf8.count <= 4096, !ClipboardPrivacy.sensitive(s), !s.contains("\\"), !s.unicodeScalars.contains(where: { CharacterSet.whitespacesAndNewlines.union(.controlCharacters).contains($0) }), let parts = URLComponents(string:s), parts.scheme?.lowercased() == "https", let host=parts.host, !host.isEmpty, parts.user == nil, parts.password == nil, let url=parts.url else { return nil }
        return url
    }
}
