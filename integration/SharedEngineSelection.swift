import Foundation
import CryptoKit
import Darwin

// Main owns the atomic selector. Standalone consumes it, never writes it.
// A missing selector is the legacy migration state, not an automatic downgrade.
struct SharedEngineSelection: Equatable {
    let version: String
    let script: URL
    let payloadSHA256: String?
    let metadataSHA256: String?
    private struct Selector: Decodable { let schema: Int; let phase: String; let version: String; let digest: String? }
    private struct Metadata: Decodable {
        let format: Int; let component: String; let version: String
        let uiSchema: Int; let adminAPI: Int; let peerProtocol: Int; let stateFormat: Int
        let files: [String:String]
    }
    enum Failure: LocalizedError, Equatable {
        case invalid, maintenance
        var errorDescription: String? { self == .maintenance ? "Connect engine update in progress" : "Shared engine selection failed verification" }
    }
    private static func sha(_ bytes: Data) -> String { SHA256.hash(data: bytes).map { String(format:"%02x", $0) }.joined() }
    private static func hex(_ value: String) -> Bool { value.utf8.count == 64 && value.utf8.allSatisfy { ($0 >= 48 && $0 <= 57) || ($0 >= 97 && $0 <= 102) } }
    private static func directory(_ url: URL) throws {
        let a = try FileManager.default.attributesOfItem(atPath:url.path)
        guard a[.type] as? FileAttributeType == .typeDirectory, (a[.ownerAccountID] as? NSNumber)?.uint32Value == getuid(), let mode = a[.posixPermissions] as? NSNumber, mode.intValue & 0o022 == 0 else { throw Failure.invalid }
    }
    private static func read(_ url: URL, max: Int) throws -> Data {
        let fd = open(url.path, O_RDONLY | O_NOFOLLOW | O_NONBLOCK)
        guard fd >= 0 else { throw Failure.invalid }
        let f = FileHandle(fileDescriptor:fd, closeOnDealloc:true)
        defer { try? f.close() }
        var st = stat()
        guard fstat(fd,&st) == 0, (st.st_mode & S_IFMT) == S_IFREG, st.st_uid == getuid(), st.st_mode & 0o022 == 0, st.st_size >= 0, st.st_size <= Int64(max) else { throw Failure.invalid }
        let bytes = try f.read(upToCount:max+1) ?? Data()
        guard bytes.count == Int(st.st_size) else { throw Failure.invalid }
        return bytes
    }
    static func matches(state: URL, version: String, digest: String?) -> Bool {
        let pointer = state.appendingPathComponent("engine-selection-v1.json")
        var st = stat()
        if lstat(pointer.path,&st) != 0 { return errno == ENOENT && version == EngineTrustPolicy.activeBaseline && digest == nil }
        guard let data=try? read(pointer,max:4096), let s=try? JSONDecoder().decode(Selector.self,from:data) else { return false }
        return s.schema == 1 && s.phase == "active" && s.version == version && s.digest == digest
    }
    static func load(state: URL, bundled: URL) throws -> Self {
        try directory(state)
        let pointer = state.appendingPathComponent("engine-selection-v1.json")
        var st = stat()
        if lstat(pointer.path,&st) != 0 {
            guard errno == ENOENT else { throw Failure.invalid }
            return Self(version:EngineTrustPolicy.activeBaseline,script:bundled,payloadSHA256:nil,metadataSHA256:nil)
        }
        let selector = try JSONDecoder().decode(Selector.self,from:read(pointer,max:4096))
        guard selector.schema == 1 else { throw Failure.invalid }
        if selector.phase == "blocked" { throw Failure.maintenance }
        guard selector.phase == "active" else { throw Failure.invalid }
        if selector.version == EngineTrustPolicy.activeBaseline && selector.digest == nil {
            return Self(version:selector.version,script:bundled,payloadSHA256:nil,metadataSHA256:nil)
        }
        guard selector.version != EngineTrustPolicy.activeBaseline, EngineTrustPolicy.canAttach(version:selector.version, verifiedSelection:true), let digest=selector.digest,hex(digest) else { throw Failure.invalid }
        let components=state.deletingLastPathComponent().appendingPathComponent("DropShelfConnectComponents",isDirectory:true)
        let signed=components.appendingPathComponent("signed",isDirectory:true)
        let root=signed.appendingPathComponent(digest,isDirectory:true)
        for dir in [components,signed,root] { try directory(dir) }
        let raw=try read(root.appendingPathComponent("release.json"),max:16384)
        let sig=try read(root.appendingPathComponent("release.sig"),max:64)
        guard sha(raw)==digest,sig.count==64,let key=Data(base64Encoded:EngineTrustPolicy.publicKeyBase64),sha(key)==EngineTrustPolicy.rawPublicKeySHA256,
              try Curve25519.Signing.PublicKey(rawRepresentation:key).isValidSignature(sig,for:raw) else { throw Failure.invalid }
        let m=try JSONDecoder().decode(Metadata.self,from:raw)
        guard m.format==1,m.component=="com.boski.dropshelf.connect.engine",m.version==selector.version,m.uiSchema==1,
              EngineTrustPolicy.canAttach(version:m.version,adminAPI:m.adminAPI,peerProtocol:m.peerProtocol,stateFormat:m.stateFormat,verifiedSelection:true),
              Set(m.files.keys)==Set(["server.py","manifest-v1.json"]) else { throw Failure.invalid }
        let script=root.appendingPathComponent("server.py"), manifest=root.appendingPathComponent("manifest-v1.json")
        let scriptHash=sha(try read(script,max:2*1024*1024)),ui=try read(manifest,max:65536)
        guard m.files["server.py"]==scriptHash,m.files["manifest-v1.json"]==sha(ui) else { throw Failure.invalid }
        _=try ConnectManifest.validated(ui,expectedVersion:m.version)
        return Self(version:m.version,script:script,payloadSHA256:scriptHash,metadataSHA256:digest)
    }
}
