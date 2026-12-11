import Foundation

// Independent direct requests; legacy Pending remains for manual review. No engine credentials or network access.
struct ShareInbox {
    static let maxFiles = 16
    static let maxBytes: Int64 = 256 * 1024 * 1024
    static let maxText = 262144
    static let manifestName = "manifest.json"
    struct Target: Codable, Equatable { let id: String; let name: String; let route: String }
    struct Availability: Codable { let host: UUID; let at: Date; let targets: [Target] }
    struct Intent: Codable, Equatable { let host: UUID; let target: String; let expires: Date }
    struct Batch: Codable { let schema: Int; let id: UUID; let files: [String]; let text: String?; var direct: Intent? = nil }
    struct Receipt: Codable { let id: UUID; let state: String; let detail: String; var engineBatch: String? = nil; var count: Int? = nil; var delivered: Int? = nil }
    static func write<T: Encodable>(_ value: T, to url: URL) throws {
        try JSONEncoder().encode(value).write(to: url, options: .atomic)
    }
    static func load<T: Decodable>(_ type: T.Type, from url: URL) throws -> T {
        guard try regularSize(url) <= 65536 else { throw Failure.invalid }
        return try JSONDecoder().decode(type, from: Data(contentsOf: url))
    }
    static func availabilityURL(_ root: URL) -> URL { root.appendingPathComponent("Availability-v1.json") }
    static func receiptURL(_ root: URL, _ id: UUID) -> URL { root.appendingPathComponent("Receipt-" + id.uuidString + ".json") }
    // Requests are removed once queue acceptance is recorded. On host attachment,
    // reconstruct tracking from durable receipts, never replay a queue call.
    static func queuedReceipts(_ root: URL) throws -> [UUID:Receipt] {
        try directory(root)
        var result: [UUID:Receipt] = [:]
        for url in try FileManager.default.contentsOfDirectory(at:root,includingPropertiesForKeys:nil) {
            let name=url.lastPathComponent
            guard name.hasPrefix("Receipt-"), name.hasSuffix(".json"),
                  let id=UUID(uuidString:String(name.dropFirst(8).dropLast(5))),
                  let r=try? load(Receipt.self,from:url), r.id==id, r.state=="queued",
                  let batch=r.engineBatch, !batch.isEmpty, let count=r.count, (1...maxFiles).contains(count),
                  let delivered=r.delivered, (0...count).contains(delivered) else { continue }
            result[id]=r
        }
        return result
    }
    // Require a full, exact set of distinct engine items before reporting completion.
    // Missing/partial history is not evidence of delivery. Never decrease verified progress.
    struct DeliveryItem { let id: String; let done: Bool }
    static func reconcile(_ prior: Receipt, items: [DeliveryItem], cancelled: Bool) -> Receipt {
        guard prior.state=="queued", let batch=prior.engineBatch, let count=prior.count,
              let old=prior.delivered, (1...maxFiles).contains(count), (0...count).contains(old) else { return prior }
        let completeSet=items.count==count && Set(items.map(\.id)).count==count
        let done=completeSet ? max(old,items.filter(\.done).count) : old
        if cancelled { return .init(id:prior.id,state:"cancelled",detail:"Transfer cancelled. Check Activity.",engineBatch:batch,count:count,delivered:done) }
        guard completeSet else { return prior }
        let finished=done==count && items.allSatisfy(\.done)
        if !finished && done==count { return prior }
        return .init(id:prior.id,state:finished ? "delivered" : "queued",detail:finished ? "Delivered · verified by phone" : "Delivered \(done) of \(count) files",engineBatch:batch,count:count,delivered:done)
    }
    static func available(_ root: URL, now: Date = Date()) -> Availability? {
        guard let a = try? load(Availability.self, from: availabilityURL(root)), now.timeIntervalSince(a.at) >= 0, now.timeIntervalSince(a.at) <= 15 else { return nil }
        return a
    }
    static func authorized(_ intent: Intent, host: UUID, targets: [Target], now: Date = Date()) -> Bool {
        intent.host == host && intent.expires > now && intent.expires.timeIntervalSince(now) <= 120 && !intent.target.isEmpty && targets.filter { $0.id == intent.target }.count == 1
    }
    // Atomic claim: a crash or ambiguous engine reply must never trigger a second queue call.
    static func claim(_ root: URL, expected: UUID) throws {
        let folder = requestFolder(root, expected)
        guard try read(folder).id == expected else { throw Failure.invalid }
        try FileManager.default.createDirectory(at: folder.appendingPathComponent(".direct-claimed", isDirectory: true), withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
    }
    static func claimed(_ root: URL, expected: UUID? = nil) -> Bool { FileManager.default.fileExists(atPath: (expected.map { requestFolder(root, $0) } ?? pending(root)).appendingPathComponent(".direct-claimed").path) }
    static func requests(_ root: URL) -> URL { root.appendingPathComponent("Requests-v2", isDirectory: true) }
    static func directFolder(_ root: URL, _ id: UUID) -> URL { requests(root).appendingPathComponent(id.uuidString, isDirectory: true) }
    static func requestFolder(_ root: URL, _ id: UUID) -> URL {
        let direct = directFolder(root,id)
        return FileManager.default.fileExists(atPath:direct.path) ? direct : pending(root)
    }
    static func directBatches(_ root: URL) throws -> [Batch] {
        let dir = requests(root); try directory(dir)
        var batches: [Batch] = []
        if let legacy = try? read(pending(root)), legacy.direct != nil { batches.append(legacy) }
        for folder in try FileManager.default.contentsOfDirectory(at:dir,includingPropertiesForKeys:nil).sorted(by:{$0.lastPathComponent<$1.lastPathComponent}) {
            guard let id = UUID(uuidString:folder.lastPathComponent), let b = try? read(folder), b.id == id, b.direct != nil else { continue }
            batches.append(b)
        }
        return batches
    }
    // Called only by the primary host while no local queue request is running. Never replay a claim.
    static func recoverClaim(_ root: URL, batch: Batch) throws -> Receipt {
        guard claimed(root,expected:batch.id) else { throw Failure.invalid }
        let url = receiptURL(root,batch.id)
        if let saved = try? load(Receipt.self,from:url), saved.id == batch.id, ["queued","delivered","textQueued","rejected","cancelled","uncertain"].contains(saved.state) { return saved }
        let result = Receipt(id:batch.id,state:"uncertain",detail:"Previous queue result unknown. Check Activity before resending. Original request retained.")
        try write(result,to:url);return result
    }
    enum Failure: LocalizedError {
        case unavailable, pending, invalid, tooLarge
        var errorDescription: String? {
            switch self {
            case .unavailable: return "Share inbox unavailable. Check the signed app group."
            case .pending: return "An earlier share is waiting. Review it in DropShelf Connect first."
            case .invalid: return "Unsupported or invalid shared item."
            case .tooLarge: return "Share up to 16 regular files, 256 MiB total, or 256 KiB of text."
            }
        }
    }
    #if os(macOS)
    static func sharedRoot() throws -> URL {
        guard let group = Bundle.main.object(forInfoDictionaryKey: "DropShelfShareGroup") as? String,
              !group.isEmpty, let url = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group) else { throw Failure.unavailable }
        return url.appendingPathComponent("ShareInbox-v1", isDirectory: true)
    }
    #endif
    static func directory(_ url: URL) throws {
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        let v = try url.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
        guard v.isDirectory == true, v.isSymbolicLink != true else { throw Failure.invalid }
    }
    static func pending(_ root: URL) -> URL { root.appendingPathComponent("Pending", isDirectory: true) }
    static func safeName(_ name: String) -> Bool {
        !name.isEmpty && name != "." && name != ".." && name != manifestName && name != ".direct-claimed" && !name.contains("/") && !name.contains("\\") && !name.unicodeScalars.contains(where: { CharacterSet.controlCharacters.contains($0) }) && name.utf8.count <= 220
    }
    static func regularSize(_ url: URL) throws -> Int64 {
        let v = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
        guard v.isRegularFile == true, v.isSymbolicLink != true, let size = v.fileSize, size >= 0 else { throw Failure.invalid }
        return Int64(size)
    }
    static func validate(_ batch: Batch, in folder: URL) throws -> [URL] {
        let v = try folder.resourceValues(forKeys: [.isDirectoryKey,.isSymbolicLinkKey])
        guard v.isDirectory == true, v.isSymbolicLink != true, batch.schema == 1,
              batch.files.count <= maxFiles, Set(batch.files.map { $0.precomposedStringWithCanonicalMapping.lowercased() }).count == batch.files.count,
              batch.files.allSatisfy(safeName), (batch.text != nil) == batch.files.isEmpty else { throw Failure.invalid }
        if let text = batch.text { guard !text.isEmpty, text.utf8.count <= maxText else { throw Failure.tooLarge } }
        let urls = batch.files.map { folder.appendingPathComponent($0) }
        var total: Int64 = 0
        for url in urls { let size = try regularSize(url); guard size <= maxBytes - total else { throw Failure.tooLarge }; total += size }
        return urls
    }
    static func read(_ folder: URL) throws -> Batch {
        let url = folder.appendingPathComponent(manifestName)
        guard try regularSize(url) <= Int64(maxText * 6 + 8192) else { throw Failure.tooLarge }
        let batch = try JSONDecoder().decode(Batch.self, from: Data(contentsOf: url))
        _ = try validate(batch, in: folder)
        return batch
    }
    static func makeStage(_ root: URL, direct: Bool = false) throws -> URL {
        try directory(root)
        if !direct && FileManager.default.fileExists(atPath: pending(root).path) { throw Failure.pending }
        let stage = root.appendingPathComponent(".staging-" + UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: stage, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
        return stage
    }
    static func copyFile(_ source: URL, into stage: URL, names: [String], used: Int64) throws -> (String, Int64) {
        let size = try regularSize(source)
        guard names.count < maxFiles, used >= 0, used <= maxBytes, size <= maxBytes - used else { throw Failure.tooLarge }
        let original = source.lastPathComponent
        guard safeName(original) else { throw Failure.invalid }
        var name = original
        while names.contains(where: { $0.precomposedStringWithCanonicalMapping.lowercased() == name.precomposedStringWithCanonicalMapping.lowercased() }) { name = String(UUID().uuidString.prefix(8)) + "-" + original; guard safeName(name) else { throw Failure.invalid } }
        let dest = stage.appendingPathComponent(name)
        try FileManager.default.copyItem(at: source, to: dest)
        guard try regularSize(dest) == size else { throw Failure.invalid }
        return (name, size)
    }
    static func publish(_ batch: Batch, stage: URL, root: URL) throws {
        _ = try validate(batch, in: stage)
        try JSONEncoder().encode(batch).write(to: stage.appendingPathComponent(manifestName), options: .atomic)
        let destination: URL
        if batch.direct != nil { try directory(requests(root)); destination = directFolder(root,batch.id); guard !FileManager.default.fileExists(atPath:receiptURL(root,batch.id).path) else { throw Failure.pending } }
        else { destination = pending(root) }
        guard !FileManager.default.fileExists(atPath:destination.path) else { throw Failure.pending }
        try FileManager.default.moveItem(at:stage,to:destination)
    }
    // Copies files into a durable host-owned folder before queueing. Engine 0.49 references paths until delivery.
    static func importBatch(_ root: URL, to archive: URL, expected: UUID) throws -> (Batch, [URL]) {
        let source = requestFolder(root,expected), batch = try read(source)
        guard batch.id == expected else { throw Failure.invalid }
        let files = try validate(batch, in: source)
        try directory(archive)
        let dest = archive.appendingPathComponent(batch.id.uuidString, isDirectory: true)
        if FileManager.default.fileExists(atPath: dest.path) {
            let existing = try read(dest)
            guard existing.id == batch.id, existing.text == batch.text, existing.files == batch.files, existing.direct == batch.direct else { throw Failure.invalid }
            let saved = try validate(existing, in: dest)
            guard zip(files,saved).allSatisfy({ FileManager.default.contentsEqual(atPath: $0.0.path,andPath: $0.1.path) }) else { throw Failure.invalid }
            return (existing,saved)
        }
        let stage = archive.appendingPathComponent(".import-" + UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: stage, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
        defer { try? FileManager.default.removeItem(at: stage) }
        var names: [String] = [], used: Int64 = 0
        for file in files { let (name, size) = try copyFile(file, into: stage, names: names, used: used); names.append(name); used += size }
        let imported = Batch(schema: 1, id: batch.id, files: names, text: batch.text, direct: batch.direct)
        _ = try validate(imported, in: stage)
        try JSONEncoder().encode(imported).write(to: stage.appendingPathComponent(manifestName), options: .atomic)
        try FileManager.default.moveItem(at: stage, to: dest)
        return (imported, names.map { dest.appendingPathComponent($0) })
    }
    static func discard(_ root: URL, expected: UUID) throws {
        let url = requestFolder(root,expected)
        guard try read(url).id == expected else { throw Failure.invalid }
        try FileManager.default.removeItem(at: url)
    }
}
