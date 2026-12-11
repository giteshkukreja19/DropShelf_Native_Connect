import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

struct SharedConnectLease: Decodable { let primary: Bool }
struct SharedConnectDescriptor: Decodable, Equatable {
    let schema:Int, engineVersion:String, adminPort:Int, pid:Int, token:String
    static func supportsShared(_ version:String)->Bool {
        let parts=version.split(separator:".").compactMap { Int($0) }
        return parts.count==3 && !parts.lexicographicallyPrecedes([0,42,0])
    }
    static func read(_ state:URL,expected:String)->Self? {
        let path=state.appendingPathComponent("shared-engine.json").path
        let fd=open(path,O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC)
        guard fd>=0 else { return nil }
        let file=FileHandle(fileDescriptor:fd,closeOnDealloc:true)
        defer { try? file.close() }
        var meta=stat()
        guard fstat(fd,&meta)==0,(meta.st_mode & mode_t(S_IFMT))==mode_t(S_IFREG),meta.st_uid==getuid(),meta.st_mode & 0o077 == 0,meta.st_size>0,meta.st_size<=4096,
              let bytes=try? file.read(upToCount:4097),bytes.count>0,bytes.count<=4096,
              let d=try? JSONDecoder().decode(Self.self,from:bytes),d.schema==1,d.engineVersion==expected,
              (1...65535).contains(d.adminPort),d.pid>1,d.pid<=Int(Int32.max),kill(Int32(d.pid),0)==0,
              (32...256).contains(d.token.utf8.count),d.token.utf8.allSatisfy({$0>=33 && $0<=126}) else { return nil }
        return d
    }
    static func lockAvailable(_ state:URL)->Bool {
        #if canImport(Darwin)
        let fileLock:(Int32,Int32)->Int32=flock
        #else
        let fileLock:(Int32,Int32)->Int32=flock
        #endif
        let fd=open(state.appendingPathComponent("instance.lock").path,O_RDWR | O_CREAT | O_NOFOLLOW | O_CLOEXEC,0o600)
        guard fd>=0 else { return false }
        defer { _=close(fd) }
        var meta=stat()
        guard fstat(fd,&meta)==0,(meta.st_mode & mode_t(S_IFMT))==mode_t(S_IFREG),meta.st_uid==getuid(),fileLock(fd,LOCK_EX | LOCK_NB)==0 else { return false }
        _=fileLock(fd,LOCK_UN);return true
    }
}
