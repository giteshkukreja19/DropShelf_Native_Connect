# DropShelf Connect 0.31.0 — Adaptive connection and Android UI

Update both apps. The main DropShelf application is not touched. Existing trusted credentials, received files and pending file data are retained. No new privileged Android permissions, services or external dependencies are added.

## Install
Quit the Mac companion using Cmd+Q (closing its window is not enough), extract the ZIP and run `python3 update.py && python3 build_android.py` on the Mac. Install with `"$HOME/Library/Android/sdk/platform-tools/adb" install -r DropShelf-Connect-Android-0.31.0-debug.apk`.

## Android UI
- Grouped, rounded cards in the Transfer and Settings views, compact descriptions, refreshed theme colors and larger brand icon. Existing logo assets and adaptive navigation retained.
- Files view: swipe left on a filename group, then confirm Hide. All currently listed copies in that group are hidden, not deleted. Individual copies can be hidden from their action menu. Clear History hides all currently visible records (including those outside the search filter); Restore Hidden brings them back. New transfer IDs remain visible. Files remain in app-private storage and can be exported after restoring the record.
- Received history is enumerated only on the Files page; rendered rows and snapshot are released when leaving it.

## Power policy
Settings → Connection & battery → Auto standby: Never (default), 10 minutes, 20 minutes, 30 minutes, 1 hour. The timer measures elapsed time since the Mac companion's last authenticated report of a visible, non-minimized main-capable window, or last availability when the Mac is closed/unreachable. It is maintained in memory and restarts after the Android process is killed. Ordinary menu-bar use with the window closed continues by default (Never); enabling the timeout changes that behavior. Reopening the Mac window resumes automatic functions if neither side was manually paused and a local route exists. No pairing reset.

- Normal background heartbeat is about 3 seconds; standby and manual pause reduce network work to a presence check approximately every 30 seconds when reachable, and failed checks back off to 60 seconds. Network changes may trigger an early recovery check. There is still a lightweight scheduler and foreground-service notification to allow automatic resume. Android Doze may delay checks beyond these intervals.
- The automatic clipboard and new incoming-file polls stop during pause/standby. The server preserves queued offers and existing upload/download paths. A current transfer can finish; a new receiving batch waits. The pause state clears volatile clipboard mailboxes, so copied content during pause is intentionally not replayed. Android background receiver still relies on the existing Wi-Fi Direct group lifecycle and Android's OS restrictions.
- Manual pause available in Android Settings and the persistent notification, and on the Mac's Devices section and menu bar. Each side owns its own pause switch. Resume the side that paused; if both have paused, resume both. Mac pause applies to all peers of this standalone instance. This is cooperative pause, not credential revocation or an access-control firewall. Authenticated in-flight transfers are not canceled. Existing Wi-Fi association is retained, so battery savings are from reduced background work, not shutting down the Wi-Fi radio.
- UI polling stops when Android's Activity is hidden. Mac reduces full status refreshes while its window is closed or paused; logo assets are cached. No measured RAM or battery claims: native profiling is pending.

## Verify on devices
1. Enable background connection and automatic receive. Transfer a file on router and Direct Wi-Fi; compare speed to the previous build.
2. Pause on Android and confirm Mac reports Paused (may take one presence interval); resume. Repeat from Mac. Pause during a large transfer and verify current file completes and pending items remain queued. Do not force-stop Android.
3. Set 10 minutes, close/minimize the Mac window; after the idle period verify battery standby, then reopen and allow the next check. Repeat after quitting and reopening the app. Allow 30–60 seconds plus OS/connection delays; if the route changed, rediscovery may take longer. Try with Never to verify menu-bar clipboard behavior.
4. Swipe a received row left and confirm. Restore Hidden to check actual file is intact. Check light and dark appearance.
5. For RAM and battery profiling use Activity Monitor and Android's app battery usage; compare comparable idle intervals, Wi-Fi conditions and transfer workload. No native SDK or physical devices were available in the authoring environment.

## Validation and remaining limits
Focused Python integration tests passed (pause/resume with queued/active transfers, history safety, integrity, clipboard acknowledgment and heartbeat concurrency); Java timing policy test passed; Java and Swift syntax checks passed. Not a full native build or device test. The DirectTransport.java file and brand files are unchanged from the baseline. No Shizuku or automatic unrestricted Android-to-Mac clipboard reads are implemented; existing user-triggered clipboard shortcuts remain. No changes to independent hotspot ownership, router throughput or automatic Wi-Fi restoration. Android may still suspend the foreground service or disconnect a direct Wi-Fi group.
