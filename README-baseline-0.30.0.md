# DropShelf Connect 0.30.0 — Mac transfer state repair

Mac-only update. Keep Android 0.29.0. Run `python3 update.py` after quitting the Mac companion (Cmd+Q). This does not modify the main DropShelf app or reset pairing.

- Send shelf clears only the submitted file selections after the core confirms the complete batch was queued. Failed or uncertain queue requests leave the selection intact; check the outgoing count before retrying. Original files remain in place and must remain unchanged until delivery.
- Incoming rows show byte-based progress. After two minutes without transfer request activity, a row becomes stalled. In-flight chunk reads and verification are protected from dismissal. An X hides the stalled row without deleting the partial file or manifest. It persists across restarts and resurfaces if the authenticated sender resumes that transfer ID. Hidden stalled rows no longer block direct Wi-Fi joining, though active requests and other pending transfers still do.
- Android's Incoming queue describes Mac-to-phone offers; a phone-to-Mac interrupted upload is a separate state. Reselecting a file on Android creates a new transfer ID; it does not resume an abandoned upload from an earlier session. Partial data retained by this patch is not automatically purged.
- Android source, build version, brand assets, clipboard channel and TLS transport are unchanged from 0.29.0. This patch does not diagnose the original network interruption or promise higher throughput.

Validation: Swift syntax parse, Python syntax check, stalled-entry lifecycle integration and five focused transfer/history/direct-join regression tests passed on Linux. Native Mac compilation/UI and actual phone transfer remain unverified.
