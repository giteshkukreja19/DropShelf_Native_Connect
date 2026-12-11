# Main handoff — 1.3.0 preview
Not a release or engine activation. Production Mac 1.2.23 and Android 1.2.22 remain unchanged.
The lab uses an insecure LE CoC and synthetic bytes only. A connection message is not completion. Require final acknowledgement, measured throughput and repeated offline tests before advancing.
The pure Swift route policy is a proposed shared host contract, not wired into either app. Authenticated LAN remains preferred; authenticated direct Wi-Fi next; Bluetooth only if separately authenticated and explicitly production-enabled. Active transfers cannot silently switch routes. Never equate Bluetooth connection or GATT PSM with trusted authentication.
Sharing must implement authenticated encrypted framing, replay protection, bounded streaming, cancellation, trusted identity binding and Android service lifecycle before exposing real files. Main owns host rendering and component activation; do not install a new engine from this preview.
