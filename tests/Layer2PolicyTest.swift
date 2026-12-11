import Foundation
@main struct Layer2PolicyTest {
    static func main() throws {
        let t=Date(timeIntervalSince1970:1)
        let old=WatchFolderPolicy.Entry(path:"/old",identity:"1",size:10,modified:t)
        let a=WatchFolderPolicy.Entry(path:"/new",identity:"2",size:12,modified:t)
        let b=WatchFolderPolicy.Entry(path:"/new",identity:"2",size:20,modified:t.addingTimeInterval(1))
        var watch=WatchFolderPolicy(baseline:[old]);precondition(watch.observe([old,a]).isEmpty);precondition(watch.observe([old,b]).isEmpty);precondition(watch.observe([old,b]) == [b]);precondition(watch.observe([old,b]).isEmpty)
        let c=WatchFolderPolicy.Entry(path:"/other",identity:"3",size:0,modified:t)
        precondition(watch.observe([c]).isEmpty);precondition(watch.observe([]).isEmpty);precondition(watch.observe([c]).isEmpty);precondition(watch.observe([c]) == [c]);precondition(watch.observe([old]).isEmpty)
        let parent=FileManager.default.temporaryDirectory.resolvingSymlinksInPath().standardizedFileURL
        let folder=parent.appendingPathComponent(UUID().uuidString,isDirectory:true);try FileManager.default.createDirectory(at:folder,withIntermediateDirectories:false);defer{try? FileManager.default.removeItem(at:folder)}
        let file=folder.appendingPathComponent("a.bin"),link=folder.appendingPathComponent("b.bin");try Data([1]).write(to:file);try FileManager.default.createSymbolicLink(at:link,withDestinationURL:file)
        let identity=try WatchFolderPolicy.rootIdentity(folder)
        let scanned=try WatchFolderPolicy.scan(folder,expectedRoot:identity)
        precondition(scanned.count == 1,"Expected exactly one regular file; got \(scanned.map(\.path))")
        let scannedURL=URL(fileURLWithPath:scanned[0].path)
        precondition(scannedURL.lastPathComponent == file.lastPathComponent,"Unexpected entry: \(scannedURL.path)")
        precondition(scannedURL.resolvingSymlinksInPath().standardizedFileURL.path == file.resolvingSymlinksInPath().standardizedFileURL.path,"File path mismatch: \(scannedURL.path) vs \(file.path)")
        precondition(scanned[0].size == 1,"Unexpected file size")
        do{_ = try WatchFolderPolicy.scan(folder,expectedRoot:"wrong");preconditionFailure("Changed folder accepted")}catch WatchFolderPolicy.ScanFailure.invalidRoot {}
        let rootLink=parent.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createSymbolicLink(at:rootLink,withDestinationURL:folder)
        defer{try? FileManager.default.removeItem(at:rootLink)}
        do{_ = try WatchFolderPolicy.rootIdentity(rootLink);preconditionFailure("Symbolic link root accepted")}catch WatchFolderPolicy.ScanFailure.invalidRoot {}
        precondition(RichClipboardPolicy.allowsFiles([file]));precondition(!RichClipboardPolicy.allowsFiles([file,file]));precondition(!RichClipboardPolicy.allowsFiles([link]));precondition(!RichClipboardPolicy.allowsFiles([folder]));precondition(!RichClipboardPolicy.allowsImage(Data([0,1,2])));precondition(RichClipboardPolicy.allowsImage(Data([137,80,78,71,13,10,26,10,0])))
        let q=RemoteCatalogQuery.body(device:"d",extended:true,previews:true,folder:"Camera/2026");precondition(q["previews"] as? Bool == true && q["folder"] as? String == "Camera/2026");precondition(RemoteCatalogQuery.body(device:"d",extended:true,previews:false,folder:"x")["folder"] == nil)
        let payload=Data(#"{"grant":"g","files":[{"id":"f","name":"a.jpg","folder":"Camera","thumbnail":"aabb","media":"image"}],"expiresIn":20,"pending":false,"folders":["Camera"]}"#.utf8);let reply=try JSONDecoder().decode(RemoteFileCatalog.self,from:payload);precondition(reply.folders == ["Camera"] && reply.files[0].folder == "Camera" && reply.files[0].thumbnail == "aabb")
        print("PASS folder watch stability, no replay, rich clipboard bounds and preview negotiation")
    }
}
