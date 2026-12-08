# DropShelf Connect 0.32.0 — Resource efficiency and adaptive scheduling

Update both the Mac and Android companions. This update is based on 0.31.0 and leaves the main DropShelf app, paired device credentials, encryption, downloaded files, logos and transfer framing unchanged. The Android `DirectTransport.java` implementation is identical to 0.31.0. No extra privileges or dependencies.

## Install
Quit the Mac companion using Cmd+Q, extract this ZIP, and run `python3 update.py && python3 build_android.py` on your Mac. Install Android using `"$HOME/Library/Android/sdk/platform-tools/adb" install -r DropShelf-Connect-Android-0.32.0-debug.apk`.

## Optimizations
- Deadline-driven background scheduler: one scheduled check at the next poll/retry deadline rather than waking the executor every three seconds to check if work is due. A single serial worker prevents overlapping receivers. Network/lifecycle changes coalesce into an immediate check; a 30-second watchdog remains while the background receiver is ineligible. Connected interval stays about 3 seconds; standby about 30 seconds; failures back off to at most 60 seconds. Android OS scheduling can delay these intervals.
- Lifecycle-scoped Android offer polling: the foreground two-second offer polling task is cancelled on Activity stop, restarted on start. Foreground heartbeat/recovery still runs as needed by the prior implementation. Background receiving remains owned by the service. No new background services.
- Versioned Mac status snapshots: live pending offsets, stalled flags, pairing, reachability and network state are always returned. Completed received history and the outgoing history are omitted only when the client's revision matches. A new core instance generates a fresh revision. Every state save invalidates it, including queue, completion, hidden history and revocation changes. Old clients that request `/status` without a revision receive the full response. No history deletion or duplicate completed-history cache in core.
- Owner-indexed pending offers and pending-upload IDs: avoid rescanning completed records at every idle status/offer poll. Indexes hold IDs and are invalidated on state writes. Pending progress still uses actual file sizes. Peer authorization remains enforced.
- Skip Mac pasteboard change-count reads when automatic sending is disabled; allow timer coalescing. Probe buffers allocated only on explicit test requests. Android history search rendering debounced 150 ms and last-modified timestamps read once per sort instead of repeatedly in its comparator.
- Pause-aware presence lease: allow 45 seconds between normal standby heartbeats, instead of marking a paused peer offline after 15 seconds; normal unpaused lease remains 15 seconds. Standby choices and history controls retained.

## Validation
All 25 core test methods passed across separate invocations (the first combined run hit the execution limit; heartbeat expiry was rerun separately). Java pure timing tests passed; Java and Swift source parsing passed. Synthetic local example with 1,000 completed upload records: full status 294755 bytes vs unchanged 209 bytes (99.93% smaller). This is JSON payload size only, not battery or RAM measurements. Mac/Android native build and real device testing remain necessary. No unrestricted Android clipboard access, automatic network restoration, independent hotspot ownership or additional throughput promises in this release.

## Test on devices
1. Check foreground and background sends both ways, same router and direct network. Compare the same files and conditions to 0.31.0. Confirm queued and progress status, hide/restore history, then restart both apps.
2. Enable Auto standby (10 minutes); close the Mac window. Check Android standby, reopen, and allow one check interval. Manual pause/resume should continue working on both devices.
3. Compare Android app battery usage over equivalent idle durations and Mac Activity Monitor memory, CPU and energy. Confirm clipboard shortcuts and automatic Mac-to-Android behavior; unrestricted automatic phone-to-Mac copy remains a platform limitation.
