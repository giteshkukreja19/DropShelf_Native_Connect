# DropShelf Connect Native 0.22.0 — Mac UI and received-file actions

Mac-only maintenance update based on 0.21.0. Android remains 0.21.0, and core/server.py is unchanged byte-for-byte. No change to pairing, transport, state directory, certificates or original received files. The main DropShelf app is not modified.

## Install

Quit DropShelf Connect Native. Extract the ZIP and run:

```sh
cd ~/Downloads/DropShelf-Share-Beta-0.22.0
python3 update.py
```

The installer builds the isolated Mac app and preserves the previous version as a backup. Confirm `0.22.0` with:

```sh
defaults read "$HOME/Applications/DropShelf Connect Native.app/Contents/Info.plist" CFBundleShortVersionString
```

Do not rebuild or reinstall Android for this patch. Its source is retained only for baseline reference.

## Changes

- Hide the redundant segmented picker label that wrapped vertically. Use an explicit caption, wider pairing column and larger minimum window size. Bound device names and reserve space for status controls.
- Use compact, visible native buttons in received-file rows. Only the filename/icon region is draggable, so file-action controls are separate from the drag gesture. File-type icons and middle truncation improve readability.
- Open and Reveal validate the exact recorded path, including both legacy per-transfer folders and the common received folder. Never guess by filename, since duplicate names can represent different files. A missing or inaccessible file presents an error instead of silently doing nothing. Open reports failure if macOS cannot open the file. Reveal requests Finder selection; Finder's final selection cannot be verified by this API.
- Save As uses a nonblocking save panel and a background copy. Copy to a staging folder on the destination volume; replacement of an existing regular file is atomic after the native panel confirms overwrite. Protect private application storage and preserve received originals. Display error alerts.
- The received folder button validates that the folder exists and reports launch errors.

## Verify on Mac

1. Resize the window, inspect the connection selector, generate a pairing code if needed, and verify labels stay horizontal. Do not reset a working pairing.
2. Send a new image/video from Android. Click Open, Reveal and Save As. Save a copy to Downloads, then check the copy. Test saving over an existing disposable copy, and canceling the panel. Test an older received-file row as well.
3. If an old file was removed, the history entry will remain and the action will display an explanation; receive it again if needed. No automatic guessing, migration, or deletion is performed.

## Validation and limits

Swift syntax parsing and portable Foundation file-path/export tests ran successfully on Linux, including duplicate filenames, legacy/current directories, missing files, symlinks, destination replacement and preservation of originals. The SwiftUI/AppKit build, layout, Finder integration and save-panel behavior need native Mac verification. The actual reason all three actions failed on the user's Mac is not confirmed. Wi-Fi Direct availability, background connectivity and throughput are outside this patch and remain unresolved.
