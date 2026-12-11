import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

// Never delete a selector or journal to fall back. A missing state directory is
// allowed only before first launch; errors other than ENOENT fail closed.
enum ConnectSharedSelection {
    static func stateURL() throws -> URL {
        try FileManager.default.url(for:.applicationSupportDirectory,in:.userDomainMask,appropriateFor:nil,create:false).appendingPathComponent("DropShelfConnectNative",isDirectory:true)
    }
    static func optionalRead(_ url:URL) throws -> Data? {
        var st=stat()
        if lstat(url.path,&st) != 0 {
            if errno==ENOENT { return nil }
            throw ConnectUpdateError("Cannot inspect shared selection.")
        }
        let fd=open(url.path,O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC)
        guard fd>=0 else { throw ConnectUpdateError("Cannot read shared selection.") }
        defer { close(fd) };var meta=stat()
        guard fstat(fd,&meta)==0,(meta.st_mode & mode_t(S_IFMT))==mode_t(S_IFREG),meta.st_uid==getuid(),meta.st_mode & 0o077==0,meta.st_size>=0,meta.st_size<=4096 else { throw ConnectUpdateError("Unsafe shared selection.") }
        let h=FileHandle(fileDescriptor:fd,closeOnDealloc:false);let data=try h.read(upToCount:4097) ?? Data()
        guard data.count==Int(meta.st_size),data.count<=4096 else { throw ConnectUpdateError("Shared selection changed while reading.") };return data
    }
    static func load(state:URL) throws -> ConnectSelectionRecord {
        var st=stat()
        if lstat(state.path,&st) != 0 {
            guard errno==ENOENT else { throw ConnectUpdateError("Cannot inspect Connect state directory.") }
            return .baseline
        }
        guard state.standardizedFileURL.path==state.resolvingSymlinksInPath().standardizedFileURL.path,
              (st.st_mode & mode_t(S_IFMT))==mode_t(S_IFDIR),st.st_uid==getuid(),st.st_mode & 0o077==0 else { throw ConnectUpdateError("Unsafe shared state directory.") }
        // A crashed user-initiated activation must not launch an ordinary engine
        // until the coordinator reconciles the durable transaction.
        guard try optionalRead(state.appendingPathComponent("main-one-click-v1.json")) == nil else {
            throw ConnectUpdateError("Connect update interrupted. Use More → Recover one-click update.")
        }
        return try ConnectSelectionPolicy.resolve(selector:optionalRead(state.appendingPathComponent("engine-selection-v1.json")),journal:optionalRead(state.appendingPathComponent("main-activation-journal-v1.json")))
    }
    static func matches(state:URL,version:String,digest:String?) -> Bool {
        guard let selection=try? load(state:state) else { return false }
        return selection.version==version && selection.digest==digest
    }
}
