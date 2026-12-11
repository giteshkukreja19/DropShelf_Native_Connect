import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

/// One inode, shared by both hosts. Never unlink or replace the lock file.
/// A normal host retains its lease for the process lifetime, including when
/// Connect is disabled. The coordinator must acquire an exclusive lease.
final class ConnectHostLaunchLease: @unchecked Sendable {
    static let filename = "engine-host-launch-v1.lock"
    static let admissionFilename = "engine-host-admission-v1.lock"
    enum Failure: LocalizedError {
        case unsafe, busy
        var errorDescription: String? {
            switch self {
            case .unsafe: return "Connect launch lock is unsafe or unavailable. Restart after checking the shared state directory."
            case .busy: return "Connect engine migration in progress. Restart DropShelf after it finishes."
            }
        }
    }
    private let fd: Int32
    private let path: String
    private init(fd: Int32, path: String) { self.fd = fd; self.path = path }
    deinit { close(fd) }
    static func acquire(state: URL, exclusive: Bool, admission: Bool = false) throws -> ConnectHostLaunchLease {
        guard state.standardizedFileURL.path == state.resolvingSymlinksInPath().standardizedFileURL.path else { throw Failure.unsafe }
        var dir = stat()
        guard lstat(state.path,&dir) == 0, (dir.st_mode & mode_t(S_IFMT)) == mode_t(S_IFDIR), dir.st_uid == getuid(), (dir.st_mode & 0o077) == 0 else { throw Failure.unsafe }
        let path = state.appendingPathComponent(admission ? admissionFilename : filename).path
        let fd = open(path,O_RDWR|O_CREAT|O_NOFOLLOW|O_CLOEXEC|O_NONBLOCK,0o600)
        guard fd >= 0 else { throw Failure.unsafe }
        let lease = ConnectHostLaunchLease(fd:fd,path:path)
        try lease.validate()
        let lock: (Int32,Int32) -> Int32 = flock
        guard lock(fd,(exclusive ? LOCK_EX : LOCK_SH)|LOCK_NB) == 0 else { throw Failure.busy }
        try lease.validate()
        return lease
    }
    func validate() throws {
        var opened = stat(), named = stat()
        guard fstat(fd,&opened) == 0, lstat(path,&named) == 0,
              (opened.st_mode & mode_t(S_IFMT)) == mode_t(S_IFREG),
              (opened.st_mode & 0o7777) == 0o600, opened.st_uid == getuid(), opened.st_nlink == 1,
              (named.st_mode & mode_t(S_IFMT)) == mode_t(S_IFREG),
              named.st_uid == getuid(), named.st_nlink == 1, (named.st_mode & 0o7777) == 0o600,
              opened.st_dev == named.st_dev, opened.st_ino == named.st_ino else { throw Failure.unsafe }
    }
}
