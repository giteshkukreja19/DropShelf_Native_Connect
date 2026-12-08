# DropShelf Connect 0.26.0 — Built-in Mac history cleanup

Mac-only update from 0.25.0. Keep the Android app on 0.25.0. No changes to the Android source, pairing protocol, file transport, clipboard channel or main DropShelf app.

## Install
Quit DropShelf Connect Native completely using Cmd+Q or the menu bar Quit action. Unzip and run `python3 update.py` on your Mac. The installer retains the prior app as a backup and does not reset pairing or received files.

## History cleanup
- Receiving shelves → **Clear history** → confirm: hides all completed incoming history entries, retaining files and active transfers.
- Click the small × beside an individual file to remove just that entry. Click the × beside a shelf heading to hide its completed entries. Pending transfers stay visible.
- Received folder opens the existing received-files directory; use Finder if you want to delete actual downloaded files. Legacy explicit text transfers live in separate subfolders under Received.
- Newest transfer batches appear first, based on their creation time.
- Footer **Logs** → **Clear diagnostic logs…** → confirm: truncates the running core's log and resets the inherited writer offsets. New events continue to be logged. The other menu option reveals the log in Finder.

History removal persists across restarts. Completed transfer receipts remain in the protected state file so retries cannot create duplicate files; clearing history is not secure metadata erasure and does not reclaim the existing 10,000-record beta limit. There is no restore-history UI, file deletion button or automatic retention in this patch. The cleanup endpoints are authenticated local-admin-only. The Android Files screen is unchanged.

## Verification
Run `python3 -m unittest discover -s tests -p 'test_core.py'` to validate the core, including the new cleanup tests. Native SwiftUI compilation and interaction require a Mac. See README-clipboard-baseline-0.25.0.md for clipboard, networking and device-testing limitations, which are unchanged.
