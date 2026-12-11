import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif
@main struct EngineStartupPolicyTest {
    static func main() throws {
        let fm = FileManager.default
        let dir = fm.temporaryDirectory.resolvingSymlinksInPath().appendingPathComponent(UUID().uuidString)
        try fm.createDirectory(at: dir, withIntermediateDirectories: false,attributes:[.posixPermissions:0o700])
        defer { try? fm.removeItem(at: dir) }
        let lock = dir.appendingPathComponent("instance.lock")
        precondition(EngineStartupPolicy.lockState(lock.path) == .available)
        precondition(fm.createFile(atPath: lock.path, contents: Data()))
        precondition(EngineStartupPolicy.lockState(lock.path) == .available)
        let fd = open(lock.path, O_RDWR)
        precondition(fd >= 0 && flock(fd, LOCK_EX | LOCK_NB) == 0)
        precondition(EngineStartupPolicy.lockState(lock.path) == .held)
        precondition(flock(fd, LOCK_UN) == 0); _ = close(fd)
        precondition(EngineStartupPolicy.lockState(lock.path) == .available)
        let link = dir.appendingPathComponent("link")
        try fm.createSymbolicLink(at: link, withDestinationURL: lock)
        precondition(EngineStartupPolicy.lockState(link.path) == .unavailable)
        precondition(EngineStartupPolicy.lockState(dir.path) == .unavailable)
        precondition([0,1,2,3,4,99].map(EngineStartupPolicy.retryDelay) == [2,4,8,15,15,15])
        precondition(fm.fileExists(atPath: lock.path))
        let epoch = UUID()
        func accepts(_ current: UUID = epoch, endpoint: Bool = true, running: Bool = true, cancelled: Bool = false, selected: Bool = true) -> Bool {
            EngineStartupPolicy.acceptsResponse(requestEpoch:epoch,currentEpoch:current,sameEndpoint:endpoint,running:running,cancelled:cancelled,selectionValid:selected)
        }
        precondition(accepts())
        precondition(!accepts(UUID()))
        precondition(!accepts(endpoint:false))
        precondition(!accepts(running:false))
        precondition(!accepts(cancelled:true))
        precondition(!accepts(selected:false))
        let hostPath = dir.appendingPathComponent(ConnectHostLaunchLease.filename).path
        var hostA = (try? ConnectHostLaunchLease.acquire(state:dir,exclusive:false))
        var hostB = (try? ConnectHostLaunchLease.acquire(state:dir,exclusive:false))
        precondition(hostA != nil && hostB != nil)
        let coordinator = open(hostPath,O_RDWR | O_NOFOLLOW)
        precondition(coordinator >= 0)
        precondition(flock(coordinator,LOCK_EX | LOCK_NB) != 0)
        hostA = nil; hostB = nil
        precondition(flock(coordinator,LOCK_EX | LOCK_NB) == 0)
        precondition((try? ConnectHostLaunchLease.acquire(state:dir,exclusive:false)) == nil)
        precondition(flock(coordinator,LOCK_UN) == 0); _ = close(coordinator)
        precondition((try? ConnectHostLaunchLease.acquire(state:dir,exclusive:false)) != nil)
        try fm.setAttributes([.posixPermissions:0o644],ofItemAtPath:hostPath)
        precondition((try? ConnectHostLaunchLease.acquire(state:dir,exclusive:false)) == nil)
        try fm.removeItem(atPath:hostPath)
        try fm.createSymbolicLink(atPath:hostPath,withDestinationPath:lock.path)
        precondition((try? ConnectHostLaunchLease.acquire(state:dir,exclusive:false)) == nil)
        print("Engine startup policy passed")
    }
}
