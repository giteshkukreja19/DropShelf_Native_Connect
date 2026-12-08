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
    static func candidates(_ data: Data, floor: String, includePreviews: Bool = false) throws -> [Candidate] {
        guard data.count <= 4 * 1024 * 1024, let installed = version(floor) else { throw URLError(.cannotParseResponse) }
        let releases = try JSONDecoder().decode([Release].self, from: data)
        var result = [Candidate]()
        for release in releases where !release.draft && (includePreviews || !release.prerelease) {
            let tag = release.tag_name
            guard tag.hasPrefix("v"), version(String(tag.dropFirst())) != nil else { continue }
            for asset in release.assets {
                let prefix = "Connect-Engine-", suffix = ".zip"
                guard asset.name.hasPrefix(prefix), asset.name.hasSuffix(suffix), asset.name.count > prefix.count + suffix.count, asset.size > 0, asset.size <= 8 * 1024 * 1024 else { continue }
                let v = String(asset.name.dropFirst(prefix.count).dropLast(suffix.count))
                guard let parts = version(v), installed.lexicographicallyPrecedes(parts), let url = URL(string: "https://github.com/giteshkukreja19/DropShelf_Native_Connect/releases/download/\(tag)/\(asset.name)") else { continue }
                result.append(Candidate(version: v, url: url, size: asset.size))
            }
        }
        return result.sorted { a, b in
            if a.version == b.version { return a.url.absoluteString < b.url.absoluteString }
            return version(b.version)!.lexicographicallyPrecedes(version(a.version)!)
        }
    }
}
