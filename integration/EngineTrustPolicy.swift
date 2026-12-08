import Foundation

// Production pin is compiled into trusted clients, never read from a downloaded asset.
public enum EngineTrustPolicy {
    public static let publicKeyBase64 = "epJL3PdfArzRVZSo13Qzx2X5gkTBVTlAqevfIlv2j3w="
    public static let rawPublicKeySHA256 = "79d30f75c975d8d7e367cc1d03edf105db3476ebe977eb446efe633998a57cf6"
    public static let activeBaseline = "0.42.0"
    public static let automaticActivationEnabled = false
    public static func canAttach(version: String, adminAPI: Int = 1, peerProtocol: Int = 1, stateFormat: Int = 1, verifiedSelection: Bool = false) -> Bool {
        guard adminAPI == 1, peerProtocol == 1, stateFormat == 1 else { return false }
        if version == activeBaseline { return true }
        // Only a verified committed selection can enable a newer compatible engine.
        let parts = version.split(separator:".",omittingEmptySubsequences:false)
        guard verifiedSelection, parts.count == 3 else { return false }
        let nums = parts.compactMap { part -> Int? in
            guard part.count <= 6, let n=Int(part), n >= 0, String(n)==part else { return nil }; return n
        }
        return nums.count == 3 && nums[0] == 0 && nums[1] >= 43
    }
}
