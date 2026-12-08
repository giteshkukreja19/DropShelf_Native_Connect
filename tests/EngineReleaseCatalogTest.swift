import Foundation
@main struct EngineReleaseCatalogTest {
 static func main() throws {
  let data = Data("""
  [{"tag_name":"v1.0.2","draft":false,"prerelease":true,"assets":[{"name":"Connect-Engine-0.42.0.zip","size":100}]},
  {"tag_name":"v1.1.0","draft":false,"prerelease":false,"assets":[{"name":"Connect-Engine-0.41.0.zip","size":200},{"name":"Connect-Engine-0.43.0.zip","size":200},{"name":"Connect-Engine-0.100.0.zip","size":200},{"name":"Connect-Engine-0.999.0.zip","size":99999999},{"name":"Connect-Engine-../9.0.0.zip","size":200}]},
  {"tag_name":"v9.0.0","draft":true,"prerelease":false,"assets":[{"name":"Connect-Engine-9.0.0.zip","size":200}]},
  {"tag_name":"v1.0.1","draft":false,"prerelease":false,"assets":[{"name":"DropShelf-Connect-1.0.1.dmg","size":100}]}]
  """.utf8)
  let stable = try EngineReleaseCatalog.candidates(data,floor:"0.41.0")
  precondition(stable.map(\.version) == ["0.100.0","0.43.0"])
  let beta = try EngineReleaseCatalog.candidates(data,floor:"0.41.0",includePreviews:true)
  precondition(beta.map(\.version) == ["0.100.0","0.43.0","0.42.0"])
  precondition(beta.last!.url.absoluteString.hasSuffix("/v1.0.2/Connect-Engine-0.42.0.zip"))
  let same = try EngineReleaseCatalog.candidates(data,floor:"0.100.0",includePreviews:true)
  precondition(same.isEmpty)
  print("Engine release catalog passed")
 }
}
