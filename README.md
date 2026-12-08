# DropShelf Connect 1.0.6 — native Mac and Android preview

**App version:** 1.0.6 · **Installed engine:** 0.42.0; isolated candidate 0.43.0 (not activated).

[Release notes](docs/releases/1.0.6.md) · [Previous release](docs/releases/1.0.5.md) · [Engine updater handoff](integration/ENGINE-UPDATES.md)

Build preview installers with `python3 tools/release.py`. Publication is blocked for this development milestone. Check for updates in either standalone app; install from GitHub manually.

## Development baseline

Source baseline: uploaded 0.41.0 integration kit, with the standalone installer restored from the uploaded 0.40.0 kit. The previous Android version was 0.39.0. This archive updates the standalone Mac and Android source to 0.42.0. It does not modify main DropShelf.app.

## Changes
- Authenticated loopback attachment to a single core via an owner-only per-generation descriptor, client leases and primary ownership; state lock continues to prevent concurrent servers. Standalone retry/recovery handles engine loss and compatible attachment. Secondary UI avoids automatic clipboard and Wi-Fi side effects.
- Android refreshes authenticated presence on tab navigation and foreground return; recent background success is reused only for the same pairing and route. The existing user-enabled foreground service, TLS, pairing, transfer chunks and disk protocol remain unchanged. This targets the reported disconnect but needs device testing.
- Standalone updater builds before replacing the prior app and archives the prior bundle as a ZIP outside Applications. Android debug build retains the application ID; the 1.0.6 app uses versionCode 50.

## Installation on Mac
Quit only the standalone Connect UI before running `python3 update.py`. This builds locally with macOS 14+ and Xcode Command Line Tools. It opens the new standalone app. Existing pairing data is not removed. Main must implement `integration/SHARED-ENGINE-0.42.md` and activate a compatible signed engine for actual simultaneous operation. If an old engine is running, the new standalone waits for a compatible engine rather than removing the lock. Do not force an upgrade during transfers.

## Android
Run `python3 build_android.py` on the Mac with your existing Android SDK/JDK and install `DropShelf-Connect-Android-1.0.6-debug.apk` over the old APK with the same debug signing key. Do not uninstall the old APK or clear data. Enable background connection in Android settings if you want transfers while the activity is not visible.

## Validation
Linux: Swift syntax parse, Swift Foundation manifest decoder test, pure Java ConnectionPolicy test, Python signing test and focused live core tests (attachment, authorization, duplicate lock, pairing preservation, restart/resume, outgoing integrity and pause). Native SwiftUI build and APK compilation are not available here; real Mac/Android, main-host attachment and performance tests remain required. See the host handoff and original version-specific notes for context.
