# RC8 (combined RC6–RC8) — Main handoff and Wi-Fi improvements

RC5 is the rollback baseline. App builds 148, version 1.4.0. Existing signed engine 0.43.0 remains active unless Main verifies and activates the compatible 0.46.0 signed component.

## Wi-Fi and Bluetooth
- Common LAN (router internet not required) remains preferred. Existing explicitly selected Direct Wi-Fi/hotspot path and private VPN opt-in remain unchanged. No automatic hotspot switching, new direct-radio protocol, mobile data fallback, or speed promise.
- Foreground uploads/downloads use a single route snapshot per chunk: 4 MiB LAN, shrink to 512 KiB on socket timeout/reset/EOF, gradually restore on consecutive fast full chunks. Bluetooth stays 64 KiB. Existing per-file digest, queue IDs, resume offsets and acknowledgements remain unchanged. A failed upload consults the server offset before sending again. Route changes occur between requests; no concurrent duplicate transfer or unacknowledged replay.
- Background LAN ranking uses the same bandwidth-hint policy as foreground; network transport errors can trigger bounded fallback on the next polling cycle. Background transfer retains its route until completion or failure; partial file is retained. Actual hardware throughput and battery effects remain unmeasured.
- TLS errors and HTTP errors do not count as transport failures for LAN fallback. No changes to certificate pin, token policy, or signed engine.

## RC6: local signed candidate / Main integration
1. Run the existing engine test suite, including Bluetooth 0.46.0 candidate tests, before signing. Review 0.45.0 baseline changes carried in 0.46.0. Do not share private keys.
2. With the local production private/public key paths already configured in your shell, run:
   `python3 tools/engine_asset.py --engine-version 0.46.0 --private-key "$CONNECT_PRIVATE_KEY" --public-key "$CONNECT_PUBLIC_KEY"`
   The existing signer verifies the pinned production key and rejects incompatible assets. It creates `Connect-Engine-0.46.0.zip` locally; no publication or activation. If keys are not available, stop; keep 0.43.0. Never use an ad-hoc key or edit the production pin.
3. Give Main this handoff, the RC5 handoff, the signed engine ZIP, `mac/BluetoothOfflineController.swift` and `mac/BluetoothTLSBridge.swift` from the patched source. Main owns native host wiring and signed component activation. Main must verify compatibility and signature with the existing updater, quiesce transfers, activate with rollback, and validate engine selection and clipboard API. Do not change Main-owned files from Sharing. No standalone app dependency once the Main host owns the controller; ensure only one Bluetooth host runs. Until then keep standalone running for Bluetooth.
4. Test same-LAN files both directions (100 MiB and 1 GiB), LAN without internet, Wi-Fi off Bluetooth small files, LAN recovery after failed chunk, cancellation/resume, Android locked screen and background, revocation, and Bluetooth clipboard only after signed engine activation. Validate hashes. Use the existing read-only `tools/quick_transfer_benchmark.py` for LAN effective throughput, which includes user action and disk overhead. Never claim wire speed from this benchmark.

## Verification limits
No production private key or Main source was supplied, so signing, activation, native SDK build and physical radio tests cannot be completed here. This is an installable candidate source update, not a final signed release.
