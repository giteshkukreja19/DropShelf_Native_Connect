import Foundation

// Discovery only. The host MUST authenticate the downloaded component before staging it.
struct EngineReleaseCatalog {
    static let api = URL(string: "https://api.github.com/repos/giteshkukreja19/DropShelf_Native_Connect/releases?per_page=100")!
    struct Release: Decodable { let tag_name: String; let draft: Bool; let prerelease: Bool; let assets: [Asset] }
    struct Asset: Decodable { let name: String; let size: Int }
    struct Candidate: Equatable { let version: String; let url: URL; let size: Int }
    static func version(_ text: String) -> [Int]? {
        let parts = text.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 3 else { return nil }
        var result = [Int]()
        for part in parts {
            guard !part.isEmpty, part.count <= 6, part.utf8.allSatisfy({ $0 >= 48 && $0 <= 57 }), let n = Int(part), String(n) == part else { return nil }
            result.append(n)
        }
        return result
    }
    struct Decision {
        let version: String?
        let message: String
    }
    struct Inspection {
        let candidates: [Candidate]
        let decisions: [Decision]
        let releaseCount: Int
    }
    static func inspect(_ data: Data, floor: String, includePreviews: Bool = false, supportsVersion: (String) -> Bool = { _ in true }) throws -> Inspection {
        guard data.count <= 4 * 1024 * 1024, let installed = version(floor) else { throw URLError(.cannotParseResponse) }
        let releases = try JSONDecoder().decode([Release].self, from: data)
        var result = [Candidate](), decisions = [Decision]()
        for release in releases {
            // Only engine assets enter selection; sidecars never substitute for the ZIP's signed metadata.
            let assets = release.assets.filter { $0.name.hasPrefix("Connect-Engine-") }
            if assets.isEmpty {
                let tag = String(release.tag_name.unicodeScalars.filter { !CharacterSet.controlCharacters.contains($0) }.prefix(100))
                decisions.append(Decision(version:nil,message:"\(tag): no Connect-Engine ZIP asset returned by GitHub."))
                continue
            }
            for asset in assets {
                let prefix = "Connect-Engine-", suffix = ".zip"
                let v = asset.name.hasSuffix(suffix) && asset.name.count > prefix.count + suffix.count ? String(asset.name.dropFirst(prefix.count).dropLast(suffix.count)) : nil
                let parsed = v.flatMap(version)
                // Keep remote labels bounded and strip control characters for display.
                let label = String((release.tag_name + " / " + asset.name).unicodeScalars.filter { !CharacterSet.controlCharacters.contains($0) }.prefix(160))
                func note(_ reason: String) { decisions.append(Decision(version:parsed == nil ? nil : v,message:label + ": " + reason)) }
                if release.draft { note("rejected: draft release."); continue }
                if release.prerelease && !includePreviews { note("rejected: Connect preview releases are disabled."); continue }
                let tag = release.tag_name
                guard tag.hasPrefix("v"), version(String(tag.dropFirst())) != nil else { note("rejected: invalid app release tag."); continue }
                guard let v, let parsed else { note("rejected: invalid engine ZIP filename/version."); continue }
                guard asset.size > 0, asset.size <= 8 * 1024 * 1024 else { note("rejected: invalid asset size (\(asset.size) bytes)."); continue }
                guard installed.lexicographicallyPrecedes(parsed) else { note("rejected: engine \(v) is at or below accepted/staged floor \(floor)."); continue }
                guard supportsVersion(v) else { note("rejected: engine version series unsupported by this Main host."); continue }
                guard let url = URL(string: "https://github.com/giteshkukreja19/DropShelf_Native_Connect/releases/download/\(tag)/\(asset.name)") else { note("rejected: invalid asset URL."); continue }
                result.append(Candidate(version:v,url:url,size:asset.size))
                note("eligible for download; signature, signed metadata, payload hashes and manifest compatibility not yet verified.")
            }
        }
        result.sort { a,b in
            if a.version == b.version { return a.url.absoluteString < b.url.absoluteString }
            return version(b.version)!.lexicographicallyPrecedes(version(a.version)!)
        }
        decisions.sort { a,b in
            let av=a.version.flatMap(version) ?? [], bv=b.version.flatMap(version) ?? []
            if av == bv { return a.message < b.message }
            return bv.lexicographicallyPrecedes(av)
        }
        return Inspection(candidates:result,decisions:decisions,releaseCount:releases.count)
    }
    static func candidates(_ data: Data, floor: String, includePreviews: Bool = false) throws -> [Candidate] {
        try inspect(data,floor:floor,includePreviews:includePreviews).candidates
    }
}
