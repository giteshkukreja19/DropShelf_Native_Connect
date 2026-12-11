import Foundation

// Shared wire format is owned by Main; the reader deliberately never writes it.
struct ConnectSelectionRecord: Codable, Equatable {
    let schema: Int; let phase: String; let version: String; let digest: String?
    static let baseline = Self(schema:1,phase:"active",version:EngineTrustPolicy.activeBaseline,digest:nil)
    static func validDigest(_ value:String) -> Bool {
        value.utf8.count == 64 && value.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }
    static func parse(_ bytes:Data) throws -> Self {
        let object = try ConnectStrictJSON.object(bytes)
        guard ConnectStrictJSON.one(object["schema"]), Set(object.keys).isSubset(of:["schema","phase","version","digest"]),
              let phase=object["phase"] as? String, ["active","blocked"].contains(phase),
              let version=object["version"] as? String else { throw ConnectUpdateError("Invalid shared engine selector.") }
        let record=try JSONDecoder().decode(Self.self,from:bytes)
        if object.keys.contains("digest") && record.digest == nil { throw ConnectUpdateError("Invalid selector digest.") }
        guard version == EngineTrustPolicy.activeBaseline ? record.digest == nil :
                (EngineTrustPolicy.canAttach(version:version,verifiedSelection:true) && record.digest.map(validDigest) == true) else {
            throw ConnectUpdateError("Unsupported shared engine selection.")
        }
        return record
    }
}

// Main-private journal contract, reserved for the next offline coordinator.
// No phase transition authorizes a live migration in this build.
struct ConnectActivationJournal: Codable, Equatable {
    enum Phase: String, Codable { case held, commitIntent, complete }
    enum Recovery: Equatable { case inspectPrecommit, finishForwardOnly, committed }
    let schema:Int; let phase:Phase; let version:String; let digest:String
    static func parse(_ bytes:Data) throws -> Self {
        let object=try ConnectStrictJSON.object(bytes)
        guard ConnectStrictJSON.one(object["schema"]),Set(object.keys)==Set(["schema","phase","version","digest"]) else { throw ConnectUpdateError("Invalid activation journal.") }
        let j=try JSONDecoder().decode(Self.self,from:bytes)
        guard EngineTrustPolicy.canAttach(version:j.version,verifiedSelection:true),j.version != EngineTrustPolicy.activeBaseline,ConnectSelectionRecord.validDigest(j.digest) else { throw ConnectUpdateError("Invalid activation journal identity.") }
        return j
    }
    var recovery: Recovery {
        switch phase { case .held:return .inspectPrecommit;case .commitIntent:return .finishForwardOnly;case .complete:return .committed }
    }
    func permits(_ selection:ConnectSelectionRecord) -> Bool {
        phase == .complete && selection.phase == "active" && selection.version == version && selection.digest == digest
    }
}

enum ConnectSelectionPolicy {
    static func resolve(selector:Data?,journal:Data?) throws -> ConnectSelectionRecord {
        let record=try selector.map(ConnectSelectionRecord.parse) ?? .baseline
        guard record.phase == "active" else { throw ConnectUpdateError("Connect engine update blocked; coordinated recovery required.") }
        if let journal {
            let transaction=try ConnectActivationJournal.parse(journal)
            guard transaction.permits(record) else { throw ConnectUpdateError("Interrupted Connect activation; recovery required. Do not downgrade.") }
        } else if record.version != EngineTrustPolicy.activeBaseline {
            throw ConnectUpdateError("No completed Main activation journal; engine launch blocked.")
        }
        return record
    }
}
