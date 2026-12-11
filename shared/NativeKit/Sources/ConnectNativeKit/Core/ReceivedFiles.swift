import Foundation
#if canImport(Darwin)
import Darwin
#elseif canImport(Glibc)
import Glibc
#endif

// The transfer history records exact file paths. Never guess by filename:
// duplicate received filenames can represent different transfers.
public enum ReceivedFiles {
    struct Failure: LocalizedError {
        let detail: String
        var errorDescription: String? { detail }
    }
    public static func inside(_ url: URL, _ root: URL) -> Bool {
        let p = url.standardizedFileURL.resolvingSymlinksInPath().pathComponents
        let r = root.standardizedFileURL.resolvingSymlinksInPath().pathComponents
        return p.count > r.count && Array(p.prefix(r.count)) == r
    }
    public static func source(path: String?, done: Bool, root: URL) throws -> URL {
        guard done else { throw Failure(detail: "This transfer is not complete yet.") }
        guard let path = path, path.hasPrefix("/") else { throw Failure(detail: "The received file has no saved location.") }
        let url = URL(fileURLWithPath: path).standardizedFileURL
        guard inside(url, root) else { throw Failure(detail: "The recorded file is outside the received-files folder.") }
        let fm = FileManager.default
        guard fm.fileExists(atPath: url.path) else { throw Failure(detail: "This file was moved or deleted. Its history entry is still present. Receive it again to restore it.") }
        let info = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
        guard info.isRegularFile == true, info.isSymbolicLink != true, fm.isReadableFile(atPath: url.path) else { throw Failure(detail: "The received file is not a readable regular file.") }
        return url
    }
    public static func export(_ source: URL, to destination: URL, protectedRoot: URL, replace: Bool) throws {
        let fm = FileManager.default
        let src = try self.source(path: source.path, done: true, root: protectedRoot)
        let dest = destination.standardizedFileURL
        let storage = protectedRoot.deletingLastPathComponent()
        guard dest.isFileURL, !inside(dest, storage), dest.resolvingSymlinksInPath() != storage.resolvingSymlinksInPath() else { throw Failure(detail: "Choose a location outside DropShelf's received-files storage to protect the original.") }
        // Stage on the destination volume; preserve the old destination on copy failure.
        let stage = dest.deletingLastPathComponent().appendingPathComponent(".DropShelf-export-\(UUID().uuidString)", isDirectory: true)
        try fm.createDirectory(at: stage, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
        defer { try? fm.removeItem(at: stage) }
        let staged = stage.appendingPathComponent(dest.lastPathComponent)
        try fm.copyItem(at: src, to: staged)
        if replace {
            let existing = try dest.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
            guard existing.isRegularFile == true, existing.isSymbolicLink != true else { throw Failure(detail: "The destination is not a regular file.") }
            // The save panel already confirmed replacement. POSIX rename on
            // the same volume is atomic; a failed rename leaves the old file intact.
            let result = staged.path.withCString { from in dest.path.withCString { to in rename(from, to) } }
            if result != 0 { throw NSError(domain:NSPOSIXErrorDomain,code:Int(errno)) }
        } else {
            // moveItem refuses to overwrite a file that appeared after the panel closed.
            try fm.moveItem(at: staged, to: dest)
        }
    }
}
