import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif
@main struct SelectorContractTest {
    static func main() throws {
        let fm=FileManager.default, root=fm.temporaryDirectory.resolvingSymlinksInPath().appendingPathComponent(UUID().uuidString)
        try fm.createDirectory(at:root,withIntermediateDirectories:false,attributes:[.posixPermissions:0o700]);defer {try? fm.removeItem(at:root)}
        let selector=root.appendingPathComponent("engine-selection-v1.json"),journal=root.appendingPathComponent("main-activation-journal-v1.json"),oneClick=root.appendingPathComponent("main-one-click-v1.json")
        let hash=String(repeating:"a",count:64)
        func write(_ value:String,_ p:URL) throws { try Data(value.utf8).write(to:p); try fm.setAttributes([.posixPermissions:0o600],ofItemAtPath:p.path) }
        let baseline=try ConnectSharedSelection.load(state:root);precondition(baseline.version=="0.42.0")
        try write("{\"schema\":1,\"phase\":\"active\",\"version\":\"0.49.0\",\"digest\":\"\(hash)\"}",selector)
        precondition((try? ConnectSharedSelection.load(state:root))==nil)
        try write("{\"schema\":1,\"phase\":\"held\",\"version\":\"0.49.0\",\"digest\":\"\(hash)\"}",journal)
        precondition((try? ConnectSharedSelection.load(state:root))==nil)
        try write("{\"schema\":1,\"phase\":\"complete\",\"version\":\"0.49.0\",\"digest\":\"\(hash)\"}",journal)
        precondition(ConnectSharedSelection.matches(state:root,version:"0.49.0",digest:hash))
        try write("{}",oneClick);precondition(!ConnectSharedSelection.matches(state:root,version:"0.49.0",digest:hash));try fm.removeItem(at:oneClick)
        try fm.setAttributes([.posixPermissions:0o644],ofItemAtPath:selector.path);precondition((try? ConnectSharedSelection.load(state:root))==nil)
        try fm.setAttributes([.posixPermissions:0o600],ofItemAtPath:selector.path)
        let descriptor=root.appendingPathComponent("shared-engine.json")
        try write("{\"schema\":1,\"engineVersion\":\"0.49.0\",\"adminPort\":43832,\"pid\":\(getpid()),\"token\":\"\(hash)\"}",descriptor)
        precondition(SharedConnectDescriptor.read(root,expected:"0.49.0") != nil && SharedConnectDescriptor.read(root,expected:"0.48.0")==nil)
        try fm.setAttributes([.posixPermissions:0o644],ofItemAtPath:descriptor.path);precondition(SharedConnectDescriptor.read(root,expected:"0.49.0")==nil)
        let admission=try ConnectHostLaunchLease.acquire(state:root,exclusive:false,admission:true)
        precondition((try? ConnectHostLaunchLease.acquire(state:root,exclusive:true,admission:true))==nil)
        try admission.validate();withExtendedLifetime(admission) {}
        print("SelectorContract: baseline, journal, interrupted update, permissions, descriptor and admission gates passed")
    }
}
