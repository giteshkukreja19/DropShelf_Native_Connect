import Foundation
@main struct MultiDevicePolicyTest {
    static func main() {
        precondition(MultiDevicePolicy.canSelect(trusted:true,connected:true,paused:false))
        precondition(!MultiDevicePolicy.canSelect(trusted:false,connected:true,paused:false))
        precondition(!MultiDevicePolicy.canSelect(trusted:true,connected:false,paused:false))
        precondition(!MultiDevicePolicy.canSelect(trusted:true,connected:true,paused:true))
        let eligible = Set(["a","b"])
        precondition(MultiDevicePolicy.validSelection(eligible,eligible:eligible,fileCount:100))
        precondition(!MultiDevicePolicy.validSelection([],eligible:eligible,fileCount:1))
        precondition(!MultiDevicePolicy.validSelection(["a","c"],eligible:eligible,fileCount:1))
        precondition(!MultiDevicePolicy.validSelection(["a"],eligible:eligible,fileCount:101))
        let nine = Set((0..<9).map(String.init))
        precondition(!MultiDevicePolicy.validSelection(nine,eligible:nine,fileCount:1))
        precondition(MultiDevicePolicy.result(confirmed:1,total:2).contains("before retrying"))
        print("Multi-device selection policy passed")
    }
}
