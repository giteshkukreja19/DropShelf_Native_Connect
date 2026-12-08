# DropShelf Connect 0.27.0 — Android clipboard shortcuts
Android-only patch. Keep Mac 0.26.0. Existing trusted pairing and file-transfer protocol are unchanged.

## Install
Run `python3 build_android.py`, then `"$HOME/Library/Android/sdk/platform-tools/adb" install -r DropShelf-Connect-Android-0.27.0-debug.apk` on your Mac.

## Setup
1. Mac: select the trusted phone and enable Automatically receive phone clipboard (or menu bar Receive clipboard automatically). Keep the app running; the window may be closed.
2. Android: open DropShelf once and enable Background connection. Allow notifications. Keep a reachable trusted local connection.
3. Settings > Clipboard > Add Send to Mac quick tile. Approve Android's prompt, or swipe down twice, edit tiles and add Send to Mac manually.
4. Copy ordinary text in another app, swipe down, tap Send to Mac, and press Cmd+V on Mac after the success toast. The notification Send clipboard action is still available. The Settings Send current clipboard to Mac button tests the same route. Selected-text menus also offer Send to Mac (confirmation required).

A tiny focused activity reads clipboard only after explicit action, not in background. Android prevents unrestricted background clipboard reading. The shortcut needs the running connection service; it does not restore a killed service or lost direct group. Password/OTP and sensitive clipboard filtering retained. Plain text only. A send toast confirms acceptance by the Mac core, not that the clipboard toggle is enabled or that pasteboard delivery completed. The clipboard is volatile and expires after 45 seconds. The clipboard request has its own bounded pinned local transport and does not wait for a complete file transfer. No changes to DirectTransport.java or Mac core. Native Android compilation, Quick Settings behavior and real Mac paste require device testing.
