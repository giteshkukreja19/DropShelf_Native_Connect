#if canImport(CoreBluetooth) && canImport(Network)
import Foundation
import CoreBluetooth
import Network

/// Single-session opaque TLS relay to the engine's peer port, never its admin port.
/// All methods and stream callbacks execute on the main run loop. The caller owns
/// discovery, admission, peer-port verification and the enclosing session deadline.
public final class BluetoothTLSBridge: NSObject, StreamDelegate {
    private let channel: CBL2CAPChannel
    private let input: InputStream
    private let output: OutputStream
    private let connection: NWConnection
    private let ended: (String) -> Void
    private var started = false, stopped = false, ready = false
    private var sending = false, receiving = false
    private var pending = Data(), offset = 0
    private var watchdog: Timer?
    private var lastProgress = ProcessInfo.processInfo.systemUptime
    private let chunk = 8192

    public init?(channel: CBL2CAPChannel, verifiedPeerPort: UInt16, ended: @escaping (String) -> Void) {
        guard verifiedPeerPort != 0, let port = NWEndpoint.Port(rawValue: verifiedPeerPort),
              let input = channel.inputStream, let output = channel.outputStream else { return nil }
        self.channel = channel; self.input = input; self.output = output; self.ended = ended
        connection = NWConnection(host: "127.0.0.1", port: port, using: .tcp)
        super.init()
    }
    public func start() {
        precondition(Thread.isMainThread)
        guard !started, !stopped else { return }; started = true
        lastProgress = ProcessInfo.processInfo.systemUptime
        let timer = Timer(timeInterval: 1, repeats: true) { [weak self] _ in
            guard let self = self else { return }
            if ProcessInfo.processInfo.systemUptime - self.lastProgress > 30 { self.stop("Relay idle timeout") }
        }
        watchdog = timer; RunLoop.main.add(timer, forMode: .common)
        connection.stateUpdateHandler = { [weak self] state in
            guard let self = self, !self.stopped else { return }
            switch state {
            case .ready:
                guard !self.ready else { return }; self.ready = true
                self.input.delegate = self; self.output.delegate = self
                self.input.schedule(in: .main, forMode: .common)
                self.output.schedule(in: .main, forMode: .common)
                self.input.open(); self.output.open(); self.receive(); self.pumpInput()
            case .failed(_), .cancelled: self.stop("Engine connection ended")
            default: break
            }
        }
        connection.start(queue: .main)
    }
    public func stream(_ aStream: Stream, handle eventCode: Stream.Event) {
        guard !stopped else { return }
        if eventCode.contains(.errorOccurred) || eventCode.contains(.endEncountered) { stop("Bluetooth stream ended"); return }
        if aStream === input && eventCode.contains(.hasBytesAvailable) { pumpInput() }
        if aStream === output && eventCode.contains(.hasSpaceAvailable) { pumpOutput() }
    }
    private func pumpInput() {
        guard ready, !stopped, !sending, input.hasBytesAvailable else { return }
        var bytes = [UInt8](repeating: 0, count: chunk)
        let n = bytes.withUnsafeMutableBufferPointer { input.read($0.baseAddress!, maxLength: $0.count) }
        guard n > 0 else { stop("Bluetooth read ended"); return }
        sending = true
        connection.send(content: Data(bytes.prefix(n)), completion: .contentProcessed { [weak self] error in
            guard let self = self, !self.stopped else { return }; self.sending = false
            guard error == nil else { self.stop("Engine write failed"); return }
            self.lastProgress = ProcessInfo.processInfo.systemUptime; self.pumpInput()
        })
    }
    private func receive() {
        guard ready, !stopped, !receiving, pending.isEmpty else { return }; receiving = true
        connection.receive(minimumIncompleteLength: 1, maximumLength: chunk) { [weak self] data, _, complete, error in
            guard let self = self, !self.stopped else { return }; self.receiving = false
            guard error == nil else { self.stop("Engine read failed"); return }
            self.pending = data ?? Data(); self.offset = 0; self.remoteEOF = complete
            if self.pending.isEmpty && complete { self.stop("Engine stream ended"); return }
            self.pumpOutput()
        }
    }
    private var remoteEOF = false
    private func pumpOutput() {
        guard ready, !stopped else { return }
        if pending.isEmpty { if remoteEOF { stop("Engine stream ended") } else { receive() }; return }
        guard output.hasSpaceAvailable else { return }
        let n = pending.withUnsafeBytes { raw in output.write(raw.bindMemory(to: UInt8.self).baseAddress!.advanced(by: offset), maxLength: pending.count - offset) }
        guard n > 0 else { stop("Bluetooth write stalled"); return }
        offset += n; lastProgress = ProcessInfo.processInfo.systemUptime
        if offset == pending.count { pending = Data(); offset = 0 }
        DispatchQueue.main.async { [weak self] in self?.pumpOutput() }
    }
    public func stop(_ reason: String = "Relay stopped") {
        precondition(Thread.isMainThread)
        guard !stopped else { return }; stopped = true
        watchdog?.invalidate(); watchdog = nil
        connection.stateUpdateHandler = nil; connection.cancel()
        for stream in [input as Stream, output as Stream] {
            stream.delegate = nil; stream.remove(from: .main, forMode: .common); stream.close()
        }
        pending = Data(); ended(reason)
    }
}

#endif
