# DropShelf Connect Beta 0.38.0 — UI and resource optimization

Combined v0.37/v0.38, based on v0.36.0. Both apps are version 0.38.0. No changes to the main DropShelf application, trusted pairing identifiers, branding, file-transfer protocol, DirectTransport.java, ConnectionService.java, or Python core. Gboard clipboard automation remains deferred.

## Install
Quit DropShelf Connect on Mac. In this extracted package, run `python3 update.py && python3 build_android.py`, followed by `"$HOME/Library/Android/sdk/platform-tools/adb" install -r DropShelf-Connect-Android-0.38.0-debug.apk`. Use the existing debug signing key; do not uninstall. Existing data and pairing are retained.

## Resource and UI changes
- Android: one background worker for history indexing, a single in-flight scan, coalesced refresh requests, stale result suppression across page changes and app stop, cached size/modified metadata, no rebuild for identical snapshots, release history rows and metadata when hidden. Searches reuse the snapshot. Settings clipboard status checks only while Settings is visible; paused UI polling slows to 3 seconds. Swipe snapback honors system animation settings and horizontal drags do not accidentally open file actions. Repeated navigation to the same tab does not rebuild navigation decorations.
- Mac: cached grouping of received and pending entries, active/stalled groups first, initially 30 groups with Show more (all incomplete groups remain visible). Cached pending count and set-based direct-transfer detection replace repeated scans or nested ID checks. One-shot timer cadence: 1 second when active, window open or unpaused clipboard sync enabled; otherwise 3 seconds, or 4 seconds while paused. Core polling remains separately rate-limited. Added connection status chip and colored file-type/status accents. Pairing, file actions and the existing light/dark palette are retained.
- No new permission or dependency. The previous background transfer, standby, direct network restoration and clipboard features are preserved, including their existing platform limitations. See README-baseline-0.36.0.md.

## Validation and measurement
- Java HistoryIndexTest: 1,000 synthetic files, 999 visible after hiding one; deterministic order, metadata invalidation, duplicates and hidden-file preservation verified. Scan took 34.0 ms on the local Linux host (not a phone benchmark).
- Pure Swift timer policy: all 16 combinations passed. Nominal idle timer firings per minute decrease from 60 to 20 (or 15 when paused), excluding active or enabled unpaused clipboard modes. This is scheduling arithmetic, not measured power savings.
- Java timing and clipboard duplicate tests, Java syntax parsing, Swift syntax parsing, and core revision-status test passed. Native macOS/Android compilation and UI behavior not verified here. Full core suite not rerun; server and background transport files are unchanged byte-for-byte.
- Run `python3 profile_resources.py` on Mac with Android connected by USB to collect read-only process CPU/RSS and Android memory summaries. Compare before/after with the same history size, Wi-Fi route and idle duration. Actual device RAM, battery and throughput are not measured here. The history cache trades retained metadata for fewer repeated reads; no blanket RAM reduction is claimed.

## Device tests
1. Open Files, search, swipe, restore history, leave Files and return. Repeat while a background download completes. Ensure existing files are safe and list updates.
2. Open and close Mac window with clipboard disabled; check connection, standby, pause and resume. Enable clipboard and verify existing manual/keyboard mode remains responsive.
3. Test Direct Wi-Fi, router background receive, interrupted resume and optional return to router using the same file as prior versions. Verify integrity and actual transfer speed.
