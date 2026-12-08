import Foundation
@main struct ReleaseCheckTest {
    static func main() throws {
        let data = Data("""
        [{"tag_name":"v1.0.2","draft":false,"assets":[{"name":"DropShelf-Connect-1.0.2.dmg","size":100}]},
         {"tag_name":"v1.0.10","draft":false,"assets":[{"name":"DropShelf-Connect-1.0.10.dmg","size":100}]},
         {"tag_name":"v9.0.0","draft":true,"assets":[{"name":"DropShelf-Connect-9.0.0.dmg","size":100}]},
         {"tag_name":"v8.0.0","draft":false,"assets":[{"name":"DropShelf-Connect-Android-8.0.0-debug.apk","size":100}]},
         {"tag_name":"v7.0.0","draft":false,"assets":[{"name":"DropShelf-Connect-7.0.0.dmg","size":0}]}]
        """.utf8)
        let next = try ReleaseCheck.newest(data,current:"1.0.1")
        precondition(next == "1.0.10")
        let same = try ReleaseCheck.newest(data,current:"1.0.10")
        precondition(same == nil)
        precondition(ReleaseCheck.version("1.0.01") == nil)
        precondition(ReleaseCheck.version("1.0.0-beta") == nil)
        print("Release selection tests passed")
    }
}
