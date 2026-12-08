# DropShelf Connect Beta 0.39.0 — Pairing revocation and security review

Based on v0.38.0. Install both sides. The primary DropShelf application, native transfer transport, icon assets and existing signing/application identifiers are unchanged. Automatic Gboard clipboard synchronization remains deferred.

## Install
Quit the Mac companion using Cmd+Q. In the extracted folder run `python3 update.py && python3 build_android.py`, then `"$HOME/Library/Android/sdk/platform-tools/adb" install -r DropShelf-Connect-Android-0.39.0-debug.apk`. Use the same Android signing key and do not uninstall the old app. Existing pairing and downloaded files are preserved unless explicitly unpaired.

## Pairing lifecycle
- Mac: Forget device requires confirmation. The core persists revocation and returns HTTP 401 to subsequent requests from the old token, including over an existing TLS connection. Other paired devices are unaffected.
- Android: foreground, background, discovery recovery, clipboard requests and direct-network handoff distinguish HTTP 401 from the pinned peer from network timeouts and HTTP 403/409. Confirmed revocation removes the encrypted saved credential, stops reconnecting and background receiving, disables the old automatic clipboard authorization, clears the selected send list, and stops the private network. The UI indicates pairing ended and permits a new pairing. The guard holds only bounded token fingerprints; stale route callbacks are blocked from restoring a revoked credential.
- Phone-initiated Forget sends an authenticated self-unpair request; the Mac cannot be instructed to revoke another device using that request. If the Mac cannot confirm, Android offers either to retain the pairing or forget locally. Local-only forget requires manually removing the phone on the Mac later.
- Revocation cancels incomplete outbound queue entries and hides incomplete inbound entries without deleting originals, completed received files or partial data. Canceled transfers no longer block direct network switching after in-flight work ends. Old canceled manifests and partial data are retained on disk. Bytes already transmitted cannot be recalled.
- Pausing and temporary unreachability retain credentials. A phone with no route to its Mac cannot learn that it has been revoked until it next reaches that pinned Mac. Usual polling/backoff applies until the authenticated rejection is received. A failed TLS pin or timeout is not proof of revocation.

## Security review and validation
Reviewed credential storage, TLS pinning, authorization on persistent sockets, authenticated unpair ownership, queue isolation, clipboard cleanup, and revocation persistence. Added server-side authorization recheck before returning file chunks. No new permissions or dependencies.
- Core regression: 28 cases run; 27 initially passed, one new cancellation/return-to-router case failed. Unified the busy check and reran the failing case plus coordinated return, direct join, and bidirectional revocation; all four passed. No claim that the entire final suite was rerun after the fix.
- Java revocation guard, timing, history index and clipboard duplicate-window tests passed. Java and Swift syntax checks passed. Native platform compilation and end-to-end Android service/UI behavior require testing on actual devices.
- This is a focused code/security review, not an independent penetration test or production security certification. TLS pinning and high-speed DirectTransport.java unchanged. No new throughput or device battery benchmark.

## Device tests
1. Keep phone in background, with both devices connected on local Wi-Fi. Forget phone on Mac and confirm. Phone should stop reconnecting at its next authenticated request; reopen the Android app and confirm it asks to pair. Pair again and enable background/clipboard permissions as desired.
2. Repeat while on Direct Wi-Fi. The phone should stop its private session upon receipt of the revocation; return Mac to normal Wi-Fi manually if necessary.
3. Forget the Mac from Android while connected; Mac should remove that device from its paired list. Try again while offline; retain pairing or confirm local-only removal and manually forget on Mac.
4. Switch off Wi-Fi without forgetting. Restore the network. Trusted pairing should still work. Repeat pause/resume and standby; none should revoke credentials.
5. Revoke during queued/interrupted transfer. No original or completed file should be deleted. Re-pair and choose files again. Review logs and check for no retry loop after revocation.
