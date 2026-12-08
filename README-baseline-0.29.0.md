# DropShelf Connect 0.29.0 — Background receiving, clipboard delivery, branding
Update Mac and Android together. Existing pairing, history, files, and high-speed transport are retained. Main DropShelf is untouched.

## Install
Quit Connect completely (Cmd+Q), then from this directory:
```
python3 update.py && python3 build_android.py
"$HOME/Library/Android/sdk/platform-tools/adb" install -r DropShelf-Connect-Android-0.29.0-debug.apk
```

## Changes
- Background receiver holds a bounded CPU wake lock while checking and receiving, drains up to eight queued offers per pass (with a time budget between files), and logs verified bytes and elapsed milliseconds. Router reads have a shorter idle timeout; one retry at the same verified offset uses a smaller chunk. Direct Wi-Fi keeps its original 4 MiB chunks, timeouts and pinned TLS transport. A legacy Wi-Fi performance lock is attempted only on Android versions below API 34; it is not relied on for modern Android.
- Mac clipboard receiving is polled separately from transfer status, in common run-loop modes, even while the selected trusted phone's heartbeat indicator is stale. A memory-only clipboard mailbox remains pending until the Mac acknowledges the exact ID after a successful pasteboard write. A stale acknowledgement cannot discard newer content. Existing clipboard privacy rules and 45-second expiry remain.
- Android Send to Mac Quick Settings tile, notification action, and selected-text shortcut can restart an opted-in background service from a focused user action. The clipboard focus retry is longer. The main Android window is not required; a brief focused shortcut screen is required by Android. No automatic background clipboard reading, accessibility capture, root, or keyboard replacement.
- Included light/dark Connect artwork from the two preceding generated logo designs. Android uses theme-qualified resources; the Mac header follows appearance and uses a standard light .icns for Dock/Finder. The original uploaded source ZIP had no separate PNG/ICNS artwork. Menu bar and notification symbols remain legible system-style icons.

## Test
Enable Android Automatic receive and Background connection, and allow notifications. Enable Mac Automatically receive phone clipboard, select the trusted phone, and leave Mac Connect running (window may be closed). Android: copy ordinary text, swipe down, tap Send to Mac, then paste on Mac. Add the tile once from Android Connect Settings if needed. Test with the main phone app in the background. Then transfer the same 11 MB file over router Wi-Fi in foreground and background, and repeat Direct Wi-Fi. Check the Android notification and Mac Delivered indicator.

For diagnostics during a failed transfer:
```
ADB="$HOME/Library/Android/sdk/platform-tools/adb"
"$ADB" logcat -d -s DropShelfConnect AndroidRuntime > "$HOME/Desktop/DropShelf-0.29.0-Android.log"
open -R "$HOME/Desktop/DropShelf-0.29.0-Android.log"
```
Logs include transfer duration, size, route type, and retry offsets, not clipboard text. Review logs before sharing.

## Limits
No native SDK/device runtime in the Linux validation environment. Actual router speed, clipboard shortcut behavior, and the prior 60 MB/s direct result require hardware testing. Android may restrict network access in Doze or terminate the service, and direct hotspot ownership is still activity-bound. Force-stopping Connect is not supported. No new Internet fallback. Clipboard sync is text only; Android background clipboard reading requires a focused app or default IME, so a tap is still necessary.
