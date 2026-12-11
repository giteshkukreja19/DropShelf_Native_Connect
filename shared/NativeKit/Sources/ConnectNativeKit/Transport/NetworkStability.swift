import Foundation

/// Pure policy. Automatic switches never preempt an online peer or a busy/stale host.
enum NetworkStability {
    // Unverified legacy network association is deliberately disabled until the authenticated
    // transport-switching feature is implemented and tested on both platforms.
    static let privateJoinEnabled = false
    static let privateJoinUnavailable = "Private Wi-Fi joining disabled; use existing network or Bluetooth."

    struct Observation { let id: String; let since: TimeInterval }
    static func observe(_ observation: inout Observation?, id: String?, allowed: Bool, now: TimeInterval, lastAttempt: TimeInterval?) -> Bool {
        guard allowed, let id = id else { observation=nil; return false }
        if observation?.id != id { observation=Observation(id:id,since:now) }
        guard let value=observation, now-value.since >= 10 else { return false }
        return lastAttempt.map { now-$0 >= 60 } ?? true
    }

    static func joinAllowed(sameAttachment: Bool, primary: Bool, trusted: Bool, idle: Bool,
                            automatic: Bool, autoEnabled: Bool, selected: Bool, anyOnline: Bool) -> Bool {
        sameAttachment && primary && trusted && idle && (!automatic || (autoEnabled && selected && !anyOnline))
    }
    enum JoinFailure: Error {
        case interfaceUnavailable, alreadyJoined, unknownCurrent, notVisible, stateChanged, offerUnavailable, associationFailed, ambiguousNetwork
        var message: String {
            switch self {
            case .interfaceUnavailable: return "Wi-Fi interface unavailable. Enable Wi-Fi and check permissions."
            case .alreadyJoined: return "Already on the phone’s Wi-Fi. Waiting for authenticated connection."
            case .unknownCurrent: return "Current Wi-Fi unknown. Join manually to avoid losing your network."
            case .ambiguousNetwork: return "Multiple networks have the phone’s Wi-Fi name. Join the correct network manually."
            case .notVisible: return "Private Wi-Fi not visible yet. Check the phone or retry Join if the offer is still active."
            case .stateChanged: return "Join cancelled: connection, offer or transfer state changed."
            case .offerUnavailable: return "Join offer expired or unavailable. Use the phone’s current network details."
            case .associationFailed: return "Wi-Fi association failed. Use the phone’s current network details."
            }
        }
    }
}
