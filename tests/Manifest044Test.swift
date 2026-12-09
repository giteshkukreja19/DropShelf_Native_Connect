import Foundation
@main struct Test044 {
 static func main() throws {
  let file = CommandLine.arguments[1]
  let manifest = try ConnectManifest.validated(Data(contentsOf: URL(fileURLWithPath:file)),expectedVersion:"0.44.0")
  precondition(manifest.resolvedPages.count == 4)
  let releases = Data("""
  [{"tag_name":"v1.2.0","draft":false,"prerelease":true,"assets":[{"name":"Connect-Engine-0.44.0.zip","size":50000}]},{"tag_name":"v1.1.0","draft":false,"prerelease":true,"assets":[{"name":"Connect-Engine-0.43.0.zip","size":45000}]}]
  """.utf8)
  let stable = try EngineReleaseCatalog.candidates(releases,floor:"0.43.0")
  let preview = try EngineReleaseCatalog.candidates(releases,floor:"0.43.0",includePreviews:true)
  precondition(stable.isEmpty && preview.count == 1 && preview[0].version == "0.44.0" && preview[0].url.absoluteString.hasSuffix("/v1.2.0/Connect-Engine-0.44.0.zip"))
  print("0.44 manifest and preview release selection passed")
 }
}
