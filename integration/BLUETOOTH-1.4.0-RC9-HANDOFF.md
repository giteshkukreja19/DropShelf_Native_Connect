# RC9 — production reliability, build 149

RC9 requires RC8 source; source hashes protect RC5/RC8 regression baselines. RC5 remains the last user-reported working baseline. Both apps remain version 1.4.0; build 149. No changes to the signed engine, pairing identity, Bluetooth opt-in, explicit Direct Wi-Fi or VPN policy. No new radio protocol.

- Foreground route cache now expires after three seconds even during a long transfer, so Wi-Fi can be reconsidered at the next request/chunk boundary. Current in-flight requests are never switched mid-request. Existing offset recovery and TLS pin checks still apply. This does not promise instant Wi-Fi recovery: an authenticated connection still has to succeed.
- Wrapped certificate/TLS failures do not count as LAN outages for adaptive fallback.
- Serialize Bluetooth session publication against abort, guard stale capability updates and close a socket accepted after cancellation.
- macOS discovery timer, relay watchdog and stream callbacks use common run-loop modes. Close stale or duplicate channel callbacks rather than attaching a second relay.

## Main handoff
Follow the RC5 and RC8 handoffs supplied in Main-Handoff. Replace both Sharing-owned Bluetooth Swift files with the RC9 copies. Main owns host integration and signed component activation. The signed active 0.43.0 engine is untouched; 0.46.0 candidate still needs production key signing locally, verified activation and rollback checks. No private key should be uploaded. Do not start multiple host controllers for the same radio/engine. No changes to Main source in this package.

## Wi-Fi research decision
Keep current common LAN for large files, and current assisted hotspot for router-free Wi-Fi. Android supports Wi-Fi Direct group owner mode with legacy clients (https://developer.android.com/develop/connectivity/wifi/wifi-direct). That does not demonstrate a seamless Mac radio link. No verified public Mac-to-Android Wi-Fi Aware transport was established in this update. Do not add privileged AWDL or automatic network switching merely to imitate AirDrop.

## Hardware acceptance
1. Verify builds 149 and signed engine selection; test RC5 rollback if needed.
2. Send files both ways on same Wi-Fi (no internet), then disable Wi-Fi and try small files over Bluetooth. Verify SHA-256 and original file names.
3. Restore Wi-Fi during a multi-chunk Bluetooth transfer; verify authenticated route recovery without duplicate writes. Drop Wi-Fi mid-LAN upload; verify resume offset and final hash. Test direct mode and private VPN opt-in separately.
4. Cancel and revoke pairing mid-transfer; turn off Bluetooth option; confirm no stale session returns. Test dragging UI/menu while Mac Bluetooth relay is active, Android background and lock, permission revocation, and repeated reconnects. Measure sustained throughput and battery rather than assuming improvement.
5. Test offline clipboard only after signed 0.46.0 activation. Verify Main alone with standalone closed after Main integrates the controller. Do not publish until these checks pass.

Native compilation, physical radio tests, full background behavior, signing and activation remain unverified here.
