import Foundation

@main struct ReceivedFilesTest {
    static func main() throws {
        let fm = FileManager.default
        let tmp = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? fm.removeItem(at:tmp) }
        let root = tmp.appendingPathComponent("State/Received")
        let legacy = root.appendingPathComponent("legacy")
        let common = root.appendingPathComponent("Files")
        for folder in [legacy,common] { try fm.createDirectory(at:folder,withIntermediateDirectories:true) }
        let a = legacy.appendingPathComponent("test.txt")
        let b = common.appendingPathComponent("test.txt")
        try Data("old".utf8).write(to:a); try Data("new".utf8).write(to:b)
        let source = try ReceivedFiles.source(path:a.path,done:true,root:root)
        precondition(source == a)
        let commonSource = try ReceivedFiles.source(path:b.path,done:true,root:root)
        precondition(commonSource == b)
        let out = tmp.appendingPathComponent("export.txt")
        try ReceivedFiles.export(source,to:out,protectedRoot:root,replace:false)
        let saved = try Data(contentsOf:out); precondition(saved == Data("old".utf8))
        for (path, done) in [(nil,true),(a.path,false),(out.path,true),(root.appendingPathComponent("missing").path,true),(common.path,true)] as [(String?,Bool)] {
            do { _ = try ReceivedFiles.source(path:path,done:done,root:root); fatalError("Invalid path accepted") } catch {}
        }
        let link = common.appendingPathComponent("link")
        try fm.createSymbolicLink(at:link,withDestinationURL:out)
        do { _ = try ReceivedFiles.source(path:link.path,done:true,root:root); fatalError("External symlink accepted") } catch {}
        do { try ReceivedFiles.export(b,to:out,protectedRoot:root,replace:false); fatalError("Unexpected overwrite") } catch {}
        do { try ReceivedFiles.export(b,to:a,protectedRoot:root,replace:true); fatalError("History overwritten") } catch {}
        let still = try Data(contentsOf:out); precondition(still == saved)
        let original = try Data(contentsOf:b); precondition(original == Data("new".utf8))
        try ReceivedFiles.export(b,to:out,protectedRoot:root,replace:true)
        let replaced = try Data(contentsOf:out); precondition(replaced == original)
        let legacyOriginal = try Data(contentsOf:a); precondition(legacyOriginal == saved)
        print("Received-file path and export checks passed")
    }
}
