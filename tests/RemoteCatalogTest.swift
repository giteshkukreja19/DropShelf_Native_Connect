import Foundation
@main struct RemoteCatalogTest {
    static func main() throws {
        let legacy = Data(#"{"grant":"g","files":[{"id":"f","name":"file"}],"expiresIn":60,"pending":false}"#.utf8)
        let old = try JSONDecoder().decode(RemoteFileCatalog.self, from:legacy)
        precondition(old.files[0].size == nil && old.files[0].symbol == "doc" && old.nextOffset == nil)
        let modern = Data(#"{"grant":"g","files":[{"id":"f","name":"file","media":"image","size":1024}],"expiresIn":60,"pending":false,"total":24,"nextOffset":20}"#.utf8)
        let new = try JSONDecoder().decode(RemoteFileCatalog.self, from:modern)
        precondition(new.total == 24 && new.nextOffset == 20 && new.files[0].symbol == "photo")
        precondition(RemoteCatalogQuery.body(device:"d",extended:false,query:"a",filter:.media).count == 1)
        let b = RemoteCatalogQuery.body(device:"d",extended:true,query:String(repeating:"😀",count:110)+"\n",filter:.video,grant:"g",offset:20)
        precondition((b["query"] as? String)?.unicodeScalars.count == 100 && b["kind"] as? String == "video" && b["offset"] as? Int == 20 && b["grant"] as? String == "g")
        print("PASS remote catalog compatibility, filter, pagination and bounds")
    }
}
