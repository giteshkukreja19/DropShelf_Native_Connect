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

