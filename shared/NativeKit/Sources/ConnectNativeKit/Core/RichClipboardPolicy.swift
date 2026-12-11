import Foundation

enum RichClipboardPolicy {
    static let imageLimit = 16 * 1024 * 1024
    static let fileLimit = 16
    static func allowsFiles(_ urls: [URL]) -> Bool {
        guard (1...fileLimit).contains(urls.count), Set(urls).count == urls.count else { return false }
        return urls.allSatisfy { url in
            guard url.isFileURL, let values = try? url.resourceValues(forKeys: [.isRegularFileKey,.isSymbolicLinkKey]) else { return false }
            return values.isRegularFile == true && values.isSymbolicLink != true
        }
    }
    static func allowsImage(_ bytes: Data) -> Bool {
        (8...imageLimit).contains(bytes.count) && bytes.prefix(8) == Data([137,80,78,71,13,10,26,10])
    }
}
