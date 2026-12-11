import Foundation
@main struct NetworkStabilityTest {
    static func main() {
        var o: NetworkStability.Observation?
        func step(_ id: String?, _ allowed: Bool, _ now: Double, _ last: Double? = nil) -> Bool {
            NetworkStability.observe(&o,id:id,allowed:allowed,now:now,lastAttempt:last)
        }
        precondition(!step("a",true,0)); precondition(!step("a",true,9.9)); precondition(step("a",true,10))
        precondition(!step("a",false,11)); precondition(o == nil)
        precondition(!step("a",true,12)); precondition(!step("b",true,22)); precondition(!step("b",true,31.9)); precondition(step("b",true,32))
        precondition(!step("b",true,50,32)); precondition(step("b",true,92,32))
        precondition(!step(nil,true,93)); precondition(o == nil)
        // Exhaustively cover join guards. Manual joins are explicit; automatic joins
        // must never preempt an online peer, ignore user preference or change recipient.
        var combinations=0
        for mask in 0..<256 {
            let b=(0..<8).map { (mask & (1 << $0)) != 0 }
            let expected=b[0] && b[1] && b[2] && b[3] && (!b[4] || (b[5] && b[6] && !b[7]))
            precondition(NetworkStability.joinAllowed(sameAttachment:b[0],primary:b[1],trusted:b[2],idle:b[3],automatic:b[4],autoEnabled:b[5],selected:b[6],anyOnline:b[7]) == expected)
            combinations += 1
        }
        print("Network stability policy passed (\(combinations) join states)")
    }
}
