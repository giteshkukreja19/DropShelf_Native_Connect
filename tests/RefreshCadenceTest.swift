import Foundation
@main struct RefreshCadenceTest {
    static func main() {
        for active in [false,true] { for open in [false,true] { for paused in [false,true] { for clipboard in [false,true] {
            let value=RefreshCadence.interval(active:active,windowOpen:open,paused:paused,clipboardEnabled:clipboard)
            if active || open || (!paused && clipboard) { precondition(value == 1) }
            else { precondition(value == (paused ? 4 : 3)) }
        } } } }
        print("16 scheduler combinations passed; idle nominal timer fires/minute: 60 -> 20, paused -> 15")
    }
}
