#if canImport(CryptoKit)
import Foundation
import CryptoKit

// One instance per direction, per freshly authenticated session. Never reuse keys.
// Not a pairing protocol. Caller must supply distinct, fresh directional keys.
final class BluetoothRecord {
    enum Failure: Error { case invalid, exhausted }
    private let key: SymmetricKey
    private var sequence: UInt64 = 0
    private let lock = NSLock()
    init(key: Data) throws {
        guard key.count == 32 else { throw Failure.invalid }
        self.key = SymmetricKey(data: key)
    }
    private func header() -> Data {
        var n = sequence.bigEndian
        return withUnsafeBytes(of: &n) { Data($0) }
    }
    private func nonce(_ h: Data) throws -> AES.GCM.Nonce {
        try AES.GCM.Nonce(data: Data(repeating: 0, count: 4) + h)
    }
    func seal(_ plain: Data) throws -> Data {
        lock.lock(); defer { lock.unlock() }
        guard !plain.isEmpty, plain.count <= 16384 else { throw Failure.invalid }
        guard sequence < UInt64(Int64.max) else { throw Failure.exhausted }
        let h = header()
        let box = try AES.GCM.seal(plain, using: key, nonce: nonce(h), authenticating: h)
        sequence += 1
        return h + box.ciphertext + box.tag
    }
    func open(_ record: Data) throws -> Data {
        lock.lock(); defer { lock.unlock() }
        guard record.count >= 25, record.count <= 16408, sequence < UInt64(Int64.max) else { throw Failure.invalid }
        let h = header()
        guard Data(record.prefix(8)) == h else { throw Failure.invalid }
        let box = try AES.GCM.SealedBox(nonce: nonce(h), ciphertext: Data(record.dropFirst(8).dropLast(16)), tag: Data(record.suffix(16)))
        let plain = try AES.GCM.open(box, using: key, authenticating: h)
        sequence += 1
        return plain
    }
}

#endif
