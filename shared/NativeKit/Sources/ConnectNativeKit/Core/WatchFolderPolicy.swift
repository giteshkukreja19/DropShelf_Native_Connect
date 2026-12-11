import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

/// Session-only watch ledger. Baseline entries are never sent; each new stable identity
/// is attempted at most once, including uncertain queue outcomes.
struct WatchFolderPolicy {
    struct Entry: Equatable, Sendable {
        let path: String; let identity: String; let size: Int64; let modified: Date
    }
    enum ScanFailure: LocalizedError { case invalidRoot, tooManyEntries
        var errorDescription: String? { self == .invalidRoot ? "Watch folder changed or is unavailable" : "Watch folder has too many entries (maximum 2048)" }
    }
    static func rootIdentity(_ root: URL) throws -> String {
        guard root.isFileURL,root.standardizedFileURL.path == root.resolvingSymlinksInPath().standardizedFileURL.path else {throw ScanFailure.invalidRoot}
        var info=stat();guard lstat(root.path,&info)==0,(info.st_mode & mode_t(S_IFMT)) == mode_t(S_IFDIR) else {throw ScanFailure.invalidRoot}
        return "\(info.st_dev):\(info.st_ino)"
    }
    static func scan(_ root: URL, expectedRoot: String) throws -> [Entry] {
        guard try rootIdentity(root)==expectedRoot else {throw ScanFailure.invalidRoot}
        let manager=FileManager.default
        guard let e=manager.enumerator(at:root,includingPropertiesForKeys:[.isRegularFileKey,.isSymbolicLinkKey,.fileSizeKey,.contentModificationDateKey,.fileResourceIdentifierKey],options:[.skipsSubdirectoryDescendants,.skipsHiddenFiles]) else {throw ScanFailure.invalidRoot}
        var rows:[Entry]=[];var visited=0
        for case let url as URL in e {
            visited+=1;guard visited<=maximumEntries else {throw ScanFailure.tooManyEntries}
            let v=try url.resourceValues(forKeys:[.isRegularFileKey,.isSymbolicLinkKey,.fileSizeKey,.contentModificationDateKey,.fileResourceIdentifierKey])
            guard v.isRegularFile == true,v.isSymbolicLink != true,let size=v.fileSize,let modified=v.contentModificationDate else {continue}
            var info=stat();guard lstat(url.path,&info)==0,(info.st_mode & mode_t(S_IFMT)) == mode_t(S_IFREG),Int64(info.st_size)==Int64(size) else {continue}
            rows.append(.init(path:url.path,identity:"\(info.st_dev):\(info.st_ino)",size:Int64(size),modified:modified))
        }
        guard try rootIdentity(root)==expectedRoot else {throw ScanFailure.invalidRoot}
        return rows
    }
    static let maximumEntries = 2048
    static let maximumBatch = 16
    private var known: Set<String>
    private var candidates: [String: Entry] = [:]
    init(baseline: [Entry]) { known = Set(baseline.map(\.path)) }
    mutating func observe(_ entries: [Entry]) -> [Entry] {
        guard entries.count <= Self.maximumEntries, known.count <= Self.maximumEntries else { return [] }
        let next = entries.filter { !known.contains($0.path) && $0.size >= 0 }
        var current: [String: Entry] = [:]; var stable: [Entry] = []
        for entry in next.sorted(by: { $0.path < $1.path }) {
            current[entry.path] = entry
            if candidates[entry.path] == entry && stable.count < Self.maximumBatch && known.count < Self.maximumEntries {
                stable.append(entry); known.insert(entry.path)
            }
        }
        candidates = current.filter { !known.contains($0.key) }
        return stable
    }
}
