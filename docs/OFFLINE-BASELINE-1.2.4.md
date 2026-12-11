# Offline sharing — 1.2.4 engineering baseline

Scope: diagnostics-only source milestone. Android remains 1.2.3; Mac and installed shared engine remain unchanged. Source audit reconstructed from the supplied release/update archives (not a live checkout of the user's Mac). 0.43.0 and signed 0.44.0 payloads are frozen. 0.45.0 manifest candidate is not activated by this package.

## Source findings

| Area | Existing implementation | Gap / next action |
|---|---|---|
| Discovery | `core/server.py` UDP DS17/DS21PAIR discovery, DNS-SD pairing advertisement; Android direct discovery | No BLE capability negotiation. Current IP discovery needs a reachable local link. |
| Router-free link | `DirectSession.java` creates Android LocalOnlyHotspot or Wi-Fi P2P group; `mac/Main.swift` CoreWLAN scan/associate and restore | Existing automatic credential handoff (`/v1/direct-offer`) needs an already reachable, trusted on-link peer. Manual fallback exists. Add authenticated out-of-band control channel; do not duplicate hotspot logic. A Mac joining an Android-created group as a Wi-Fi client is not native Wi-Fi Direct interoperability. |
| Trust | `core/server.py` pinned TLS (minimum 1.2), pairing invite + approval and bearer tokens; direct transport pin checks | Prove mutual peer identity on BLE, bind transcript to existing trust, support authenticated channel negotiation without exposing bearer tokens in advertisements. Audit storage and revocation before introducing a new protocol. No new crypto in this milestone. |
| Transfer | core upload offsets and finish hash, download ranges and acknowledgement, 8 MiB chunk cap; Android partial-file handling and 1.2.3 safe publication | Preserve checkpoints, queue IDs and receiver isolation. Validate crash recovery and network changes on real devices; no claim of fully transparent route migration. |
| Android lifecycle | `ConnectionService.java` connected-device foreground service, scheduled ticks and network callback; Activity also has workers | Review duplicate ownership, power use and handover with real background tests; avoid assuming foreground service defeats all OS restrictions. |
| Route ranking | `RouteRanking.java` ranks estimated bandwidth, VPN and failed routes | Estimates are not measurements. Add measured per-route observations after baseline. |
| Main | Existing shared engine, versioned manifest and activation contract | No Main changes. BLE proof of concept must be isolated; later host bridge may require a versioned capability handoff. |

## Collect baseline before adding BLE

1. Open Connect on Mac and Android, use same Wi-Fi, wait until paired and connected. Prefer USB ADB for consistent diagnostics; wireless ADB can disappear when the phone switches networks. Never enable debugging solely for production users.
2. Run `python3 tools/offline_baseline.py --phase idle --seconds 30 --output baseline-idle.json` from source. No file transfers during idle sample.
3. Run active samples in a second terminal while transferring a fresh non-sensitive file in each direction. For repeatable speed comparisons use a known file (e.g. `mkfile 256m /tmp/ds-baseline.bin` on Mac if the path is unused), record byte count and elapsed time separately, compare SHA-256 of source and received file if independently accessible. Report failed/incomplete runs separately; do not interpret event counts as unique verified bytes. Avoid filling disk and remove only the explicitly created benchmark copies after verification.
4. Run `--phase background --seconds 60` while switching apps/locking phone during a transfer. Record permission/battery saver state manually. With USB ADB, sampling can keep hardware awake; repeat without ADB to validate real background behavior.
5. Existing router-free test: use Android's private-network option; disconnect from common router, join the Android-created network on Mac with consent and preserve previous network. Try a file in both directions. Use `--phase router-free --no-android` if ADB is unavailable. Manual join is not evidence of automatic offline discovery. Test separately with no mobile data/internet and with both devices off all routers before negotiation. Do not disconnect a network during an important transfer.

Reports sample local engine version, device counts/routes, pause and queue counts, process CPU/RSS, Android PSS/recent CPU if ADB available, and allowlisted new engine-event counts. No tokens, device names, paths, SSIDs, serials, filenames or contents are written. Diagnostic sampling adds some overhead. `null` means unavailable, not zero. CPU windows and samples are not accurate battery or energy measurements; use platform profilers for that later. A report cannot prove offline operation or transfer integrity by itself. No actual speed/energy figures available from the development container.

## Phase 2 acceptance gate

Isolated opt-in BLE proof of concept, with no production pairing changes or file transfer: scan/advertise, capability exchange, expiration, permission-denied and radio-off behavior. Verify both Mac/Android roles with no common router. Never broadcast stable credentials or treat discovery as trust. Prove a secure channel using reviewed trust bindings before transmitting hotspot credentials. Only integrate a verified transport after collecting real-device results. Retain LAN as default; do not activate or publish candidate engines during these experiments.
