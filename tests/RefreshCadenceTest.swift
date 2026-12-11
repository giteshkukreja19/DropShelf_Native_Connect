import Foundation
@main struct RefreshCadenceTest {
    @MainActor static func main() async throws {
        for active in [false,true] { for open in [false,true] { for paused in [false,true] { for clipboard in [false,true] {
            let value=RefreshCadence.interval(active:active,windowOpen:open,paused:paused,clipboardEnabled:clipboard)
            if active || open || (!paused && clipboard) { precondition(value == 1) }
            else { precondition(value == (paused ? 4 : 3)) }
        } } } }
        var gate = MaintenanceTickGate()
        precondition(gate.begin()); precondition(!gate.begin()); gate.end(); precondition(gate.begin()); gate.end(); precondition(!gate.busy)
        struct Sample: Codable, Sendable, Equatable { let values: [String] }
        precondition(!StatusDecodePolicy.usesBackground(65535))
        precondition(StatusDecodePolicy.usesBackground(65536))
        for count in [1, 10000] {
            let sample = Sample(values:Array(repeating:"0123456789",count:count))
            let bytes = try JSONEncoder().encode(sample)
            let decoded = try await StatusDecodePolicy.decode(Sample.self,from:bytes)
            precondition(decoded == sample)
        }
        for count in [1, 70000] {
            do {
                _ = try await StatusDecodePolicy.decode(Sample.self,from:Data(repeating:0,count:count))
                preconditionFailure("Malformed snapshot accepted")
            } catch is DecodingError { }
        }
        print("Snapshot decode tests passed")
        print("16 scheduler combinations passed; idle nominal timer fires/minute: 60 -> 20, paused -> 15")
    }
}
