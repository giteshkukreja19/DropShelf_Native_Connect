import Foundation
@main struct Tests {
    static func main() throws {
        let valid=String(repeating:"a",count:32)
        precondition(ConnectTransferControl.body(device:valid,batch:valid,direction:"incoming",paused:true)?["action"]=="resume")
        precondition(ConnectTransferControl.body(device:"invalid",batch:valid,direction:"incoming",paused:false)==nil)
        precondition(ConnectTransferControl.body(device:valid,batch:valid,direction:"other",paused:false)==nil)
        precondition(ConnectStorageSample(availableBytes:1,totalBytes:5).valid)
        precondition(!ConnectStorageSample(availableBytes:6,totalBytes:5).valid)
        let p=ConnectDevicePermissions(receiveFiles:false,sendFiles:true,clipboard:false,deviceStatus:true,remoteFiles:false)
        precondition(p.wire.count==5 && p.wire["receiveFiles"]==false)
        print("PASS: Layer 1 shared device and transfer wire policies")
    }
}
