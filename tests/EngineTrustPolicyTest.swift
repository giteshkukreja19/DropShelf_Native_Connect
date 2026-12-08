import Foundation
@main struct EngineTrustPolicyTest {
    static func main() {
        precondition(EngineTrustPolicy.canAttach(version: "0.42.0"))
        precondition(!EngineTrustPolicy.canAttach(version: "0.43.0"))
        precondition(EngineTrustPolicy.canAttach(version: "0.43.0",verifiedSelection:true))
        precondition(EngineTrustPolicy.canAttach(version: "0.44.2",verifiedSelection:true))
        precondition(!EngineTrustPolicy.canAttach(version: "1.0.0",verifiedSelection:true))
        precondition(!EngineTrustPolicy.canAttach(version: "0.043.0",verifiedSelection:true))
        precondition(!EngineTrustPolicy.canAttach(version: "0.43.0",stateFormat:2,verifiedSelection:true))
        precondition(!EngineTrustPolicy.canAttach(version: "0.41.0"))
        precondition(!EngineTrustPolicy.canAttach(version: "0.42.0",adminAPI: 2))
        precondition(!EngineTrustPolicy.canAttach(version: "0.42.0",peerProtocol: 2))
        precondition(!EngineTrustPolicy.canAttach(version: "0.42.0",stateFormat: 2))
        precondition(Data(base64Encoded: EngineTrustPolicy.publicKeyBase64)?.count == 32)
        precondition(!EngineTrustPolicy.automaticActivationEnabled)
        print("Engine trust policy passed")
    }
}
