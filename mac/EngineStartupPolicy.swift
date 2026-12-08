import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

// Never unlink an instance lock. The engine remains the final arbiter of races.
enum EngineStartupPolicy {
    enum LockState: Equatable { case available, held, unavailable }
    static func lockState(_ path: String) -> LockState {
        let fd = open(path, O_RDONLY | O_NOFOLLOW | O_NONBLOCK)
        if fd < 0 { return errno == ENOENT ? .available : .unavailable }
        defer { _ = close(fd) }
        var st = stat()
        guard fstat(fd, &st) == 0, (st.st_mode & S_IFMT) == S_IFREG, st.st_uid == getuid() else { return .unavailable }
        if flock(fd, LOCK_EX | LOCK_NB) == 0 {
            _ = flock(fd, LOCK_UN)
            return .available
        }
        return errno == EWOULDBLOCK || errno == EAGAIN ? .held : .unavailable
    }
    // Responses from an old connection must not modify a replacement engine's UI.
    static func acceptsResponse(requestEpoch: UUID, currentEpoch: UUID,
                                sameEndpoint: Bool, running: Bool,
                                cancelled: Bool, selectionValid: Bool) -> Bool {
        running && !cancelled && requestEpoch == currentEpoch && sameEndpoint && selectionValid
    }
    static func retryDelay(_ failures: Int) -> TimeInterval {
        [2.0, 4.0, 8.0, 15.0][max(0, min(failures, 3))]
    }
}

// Shared host lease: a coordinator must take the same file exclusively before
// offline migration. Keep this descriptor until the host process exits.
final class EngineHostLaunchLease {
    static let filename = "engine-host-launch-v1.lock"
    private let fd: Int32
    private init(_ fd: Int32) { self.fd = fd }
    deinit { _ = close(fd) }
    static func acquire(state: URL) -> EngineHostLaunchLease? {
        let path = state.appendingPathComponent(filename).path
        let fd = open(path, O_RDWR | O_CREAT | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC, mode_t(0o600))
        guard fd >= 0 else { return nil }
        var st = stat()
        guard fstat(fd, &st) == 0, (st.st_mode & S_IFMT) == S_IFREG,
              st.st_uid == getuid(), st.st_mode & 0o077 == 0, st.st_nlink == 1,
              flock(fd, LOCK_SH | LOCK_NB) == 0 else { _ = close(fd); return nil }
        return EngineHostLaunchLease(fd)
    }
}
