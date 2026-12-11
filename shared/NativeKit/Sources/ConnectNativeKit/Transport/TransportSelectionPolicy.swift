// Shared host policy; no Bluetooth implementation or activation.
public enum ConnectRoute: Equatable { case lan, directWiFi, bluetooth, unavailable }
public struct ConnectTransportPolicy {
    public static func select(trusted: Bool, lanAuthenticated: Bool, directAuthenticated: Bool, bluetoothAuthenticated: Bool, bluetoothProductionEnabled: Bool, active: ConnectRoute? = nil) -> ConnectRoute {
        guard trusted else { return .unavailable }
        let bluetooth = bluetoothAuthenticated && bluetoothProductionEnabled
        if let active = active {
            switch active {
            case .lan: return lanAuthenticated ? .lan : .unavailable
            case .directWiFi: return directAuthenticated ? .directWiFi : .unavailable
            case .bluetooth: return bluetooth ? .bluetooth : .unavailable
            case .unavailable: return .unavailable
            }
        }
        if lanAuthenticated { return .lan }
        if directAuthenticated { return .directWiFi }
        if bluetooth { return .bluetooth }
        return .unavailable
    }
}
