import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

struct ReleaseCheck {
    static let releasesPage = "https://github.com/giteshkukreja19/DropShelf_Native_Connect/releases"
    static let api = "https://api.github.com/repos/giteshkukreja19/DropShelf_Native_Connect/releases?per_page=30"
    struct Release: Decodable {
        let tag_name: String
        let draft: Bool
        let assets: [Asset]
    }
    struct Asset: Decodable { let name: String; let size: Int }
    static func version(_ text: String) -> [Int]? {
        let parts = text.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 3 else { return nil }
        var values: [Int] = []
        for part in parts {
            guard !part.isEmpty, part.count <= 8, part.utf8.allSatisfy({ $0 >= 48 && $0 <= 57 }), let n = Int(part), String(n) == part else { return nil }
            values.append(n)
        }
        return values
    }
    static func newest(_ data: Data, current: String) throws -> String? {
        guard let installed = version(current) else { throw URLError(.cannotParseResponse) }
        let releases = try JSONDecoder().decode([Release].self, from: data)
        var best = installed; var result: String?
        for release in releases where !release.draft && release.tag_name.hasPrefix("v") {
            let tag = String(release.tag_name.dropFirst())
            guard let candidate = version(tag), best.lexicographicallyPrecedes(candidate), release.assets.contains(where: { $0.name == "DropShelf-Connect-\(tag).dmg" && $0.size > 0 }) else { continue }
            best = candidate; result = tag
        }
        return result
    }
    static func check(current: String) async throws -> String? {
        var request = URLRequest(url: URL(string: api)!, timeoutInterval: 15)
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        let config = URLSessionConfiguration.ephemeral; config.timeoutIntervalForResource = 20
        let session = URLSession(configuration: config); defer { session.invalidateAndCancel() }
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200, http.url?.scheme == "https", http.url?.host == "api.github.com", data.count <= 4*1024*1024 else { throw URLError(.badServerResponse) }
        return try newest(data, current: current)
    }
}
