import Foundation

/// Host admission only. The Sharing relay still handles discovery and transport.
enum ConnectBluetoothHostPolicy {
    static func relayAllowed(ready:Bool, fresh:Bool, primary:Bool, verified:Bool, adminPort:Int) -> Bool {
        ready && fresh && primary && verified && (1...65535).contains(adminPort) && adminPort != 43831
    }
    static func validService(_ service:String) -> Bool { service.range(of:"^DSConnect-[a-f0-9]{12}$",options:.regularExpression) != nil }
    static func eligible(optIn: Bool, ready: Bool, fresh: Bool, primary: Bool,
                         verified: Bool, standaloneRunning: Bool, paused: Bool,
                         adminPort: Int, invitationAPI: Bool) -> Bool {
        optIn && relayAllowed(ready:ready,fresh:fresh,primary:primary,verified:verified,adminPort:adminPort) && !standaloneRunning && !paused && invitationAPI
    }
    static func needsDiscovery(permanent: Bool, paused: Bool, online: Bool,
                               route: String?, foreground: Bool) -> Bool {
        permanent && !paused && (!online || route == "Bluetooth" || (route ?? "").isEmpty || foreground)
    }
}
