import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

/// Bounded host-owned copies; retained after queueing because the engine reads paths later.
enum SystemShareArchive {
    static let maxFiles = 16
    static let maxBytes: Int64 = 256 * 1024 * 1024
    enum Failure: LocalizedError { case invalid, tooLarge, changed
        var errorDescription: String? { switch self { case .invalid: return "Invalid file or private archive"; case .tooLarge: return "Share exceeds the file or size limit"; case .changed: return "Source changed while copying" } }
    }
    static func privateDirectory(_ url: URL) throws {
        var info = stat()
        if lstat(url.path,&info) != 0 {
            guard errno == ENOENT else { throw Failure.invalid }
            try FileManager.default.createDirectory(at:url,withIntermediateDirectories:false,attributes:[.posixPermissions:0o700])
        }
        guard lstat(url.path,&info) == 0, (info.st_mode & mode_t(S_IFMT)) == mode_t(S_IFDIR), info.st_uid == getuid(), info.st_mode & 0o077 == 0 else { throw Failure.invalid }
    }
    static func copy(_ urls:[URL], root:URL? = nil) throws -> [URL] {
        guard (1...maxFiles).contains(urls.count) else { throw Failure.tooLarge }
        let base = try root ?? FileManager.default.url(for:.applicationSupportDirectory,in:.userDomainMask,appropriateFor:nil,create:true).appendingPathComponent("DropShelfSystemShare-v1",isDirectory:true)
        guard base.standardizedFileURL.path == base.resolvingSymlinksInPath().standardizedFileURL.path else { throw Failure.invalid }
        try privateDirectory(base)
        let batch = base.appendingPathComponent(UUID().uuidString,isDirectory:true)
        try FileManager.default.createDirectory(at:batch,withIntermediateDirectories:false,attributes:[.posixPermissions:0o700])
        var completed = false
        defer { if !completed { try? FileManager.default.removeItem(at:batch) } }
        var used:Int64 = 0; var result:[URL] = []; var names = Set<String>()
        for source in urls {
            guard source.isFileURL else { throw Failure.invalid }
            let filename = source.lastPathComponent
            guard !filename.isEmpty, filename != ".", filename != "..", filename.utf8.count <= 220, !filename.unicodeScalars.contains(where:CharacterSet.controlCharacters.contains) else { throw Failure.invalid }
            let fd = open(source.path,O_RDONLY|O_NOFOLLOW|O_NONBLOCK|O_CLOEXEC)
            guard fd >= 0 else { throw Failure.invalid }
            let input = FileHandle(fileDescriptor:fd,closeOnDealloc:true)
            defer { try? input.close() }
            var before = stat()
            guard fstat(fd,&before) == 0, (before.st_mode & mode_t(S_IFMT)) == mode_t(S_IFREG), before.st_size >= 0 else { throw Failure.invalid }
            let size = Int64(before.st_size)
            guard size <= maxBytes-used else { throw Failure.tooLarge }
            var name = filename
            while !names.insert(name.lowercased()).inserted { name = String(UUID().uuidString.prefix(8))+"-"+filename }
            let dest = batch.appendingPathComponent(name)
            let outFD = open(dest.path,O_WRONLY|O_CREAT|O_EXCL|O_NOFOLLOW|O_CLOEXEC,0o600)
            guard outFD >= 0 else { throw Failure.invalid }
            let output = FileHandle(fileDescriptor:outFD,closeOnDealloc:true)
            defer { try? output.close() }
            var count:Int64 = 0
            while let data = try input.read(upToCount:1024*1024), !data.isEmpty {
                count += Int64(data.count)
                guard count <= size && count <= maxBytes-used else { throw Failure.changed }
                try output.write(contentsOf:data)
            }
            var after = stat()
            guard count == size, fstat(fd,&after) == 0, after.st_size == before.st_size else { throw Failure.changed }
            #if canImport(Darwin)
            guard before.st_mtimespec.tv_sec == after.st_mtimespec.tv_sec, before.st_mtimespec.tv_nsec == after.st_mtimespec.tv_nsec, before.st_ctimespec.tv_sec == after.st_ctimespec.tv_sec, before.st_ctimespec.tv_nsec == after.st_ctimespec.tv_nsec else { throw Failure.changed }
            #else
            guard before.st_mtim.tv_sec == after.st_mtim.tv_sec, before.st_mtim.tv_nsec == after.st_mtim.tv_nsec, before.st_ctim.tv_sec == after.st_ctim.tv_sec, before.st_ctim.tv_nsec == after.st_ctim.tv_nsec else { throw Failure.changed }
            #endif
            try output.synchronize(); used += count; result.append(dest)
        }
        completed = true; return result
    }
}
