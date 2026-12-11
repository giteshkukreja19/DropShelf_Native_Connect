# RC12 (combined RC10–RC12), build 152

## Implemented
- Background receive selects preferred Wi-Fi again at three-second chunk boundaries, with existing LAN failure cooldown; on a classified network error, recompute the preferred route once and retry the same offset. Direct Wi-Fi remains explicit, and mode changes stop the receive. No mid-request switching, no automatic mobile data, no new pairing path.
- Foreground/background Direct Wi-Fi now use their own adaptive 512 KiB–4 MiB chunk policy. LAN and Direct Wi-Fi estimates are independent; Bluetooth remains 64 KiB. Requests are bounded to remaining file size. Final digest and acknowledgement are unchanged.
- Foreground upload/request retries stop for wrapped TLS/certificate/security errors. Do not use fallback to bypass a pin failure. A cyclic or overly deep cause chain is fail-closed.
- Engine signing tool locks exact candidate 0.46.0 hashes, using the existing pinned production key verification; active engine unchanged. No new parallel-file writes: existing offset protocol and queue ownership stay intact.

## RC10 signing / Main
Run existing candidate tests locally before signing. Use your existing key paths (never send private keys):
`python3 tools/engine_asset.py --engine-version 0.46.0 --private-key "$CONNECT_PRIVATE_KEY" --public-key "$CONNECT_PUBLIC_KEY"`
This builds a locally verified `Connect-Engine-0.46.0.zip` without publication or activation. Main owns native host wiring and verified component activation. Send Main the signed asset and Main-Handoff directory. Preserve single radio-controller ownership, quiesce transfers, verify activation/rollback and test Main with standalone closed. See RC5/RC9 contracts. Offline clipboard requires the signed compatible engine.

## RC11 direct Wi-Fi decision
Apple Wi-Fi Aware capability is device-dependent; Apple developer forum thread 827887 reports Macs lack the feature. https://developer.apple.com/forums/thread/827887 ; https://developer.apple.com/documentation/WiFiAware . Android public Wi-Fi Direct supports group owner with legacy Wi-Fi clients, but joining the group is not evidence of seamless cross-platform direct-radio connectivity. https://developer.android.com/develop/connectivity/wifi/wifi-direct . Retain same-LAN Wi-Fi and existing assisted hotspot. Do not implement privileged AWDL or automatic Wi-Fi switches. No new router-free Wi-Fi protocol in RC12.

## Acceptance
Test RC5 rollback if needed; check build 152. Test 100 MiB and 1 GiB over existing LAN in both directions, verify hashes and measure effective speed using existing quick_transfer_benchmark.py. Test with Internet absent; test Bluetooth small files Wi-Fi off, Android locked and Wi-Fi restored during background receive (route recheck after next chunk and cooldown). Test network loss, cancellation, interrupted transfer resume, explicit Direct Wi-Fi and VPN policy separately. Do not test clipboard until signed engine activation. Compare timing against RC9 under same conditions. No throughput or parallel transfer claim until measured. No native or hardware verification from this Linux environment.
