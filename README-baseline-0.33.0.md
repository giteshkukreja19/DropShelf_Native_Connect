# DropShelf Connect 0.33.0 — Automatic clipboard beta and vivid theme

Android-only update based on 0.32.0. Keep the Mac companion on 0.32.0. The included Mac sources, core and installer are the unchanged 0.32.0 baseline; do not run update.py for this release. Main DropShelf is unaffected.

## Install
Run `python3 build_android.py` on the Mac, then:

```
"$HOME/Library/Android/sdk/platform-tools/adb" install -r DropShelf-Connect-Android-0.33.0-debug.apk
```

## Automatic Phone → Mac (optional beta)
Android 10+ allows clipboard reads by the focused app or the default input method (keyboard). This implementation uses the documented default input method route. It does not use root, Shizuku, accessibility, log reading, hidden focus windows or privileged ADB grants.

1. On Mac 0.32.0, select the trusted phone and enable Automatically receive phone clipboard. Keep the companion running (menu bar is enough). Resume if paused.
2. On Android, keep Background connection enabled and select Settings → Clipboard → Phone → Mac automatically (beta). Read the privacy notice and explicitly enable it for the trusted Mac.
3. Tap Enable DropShelf Keyboard and allow the input method in Android settings. Return to DropShelf and tap Choose default keyboard. Select DropShelf Keyboard (beta). The keyboard is a basic English QWERTY/numbers/symbols keyboard, without predictive text, swipe typing, emoji picker or Gboard features. This is an optional mode; choosing Gboard again disables automatic reading, and manual shortcuts remain available.
4. Switch to another app, copy ordinary non-sensitive text, then try pasting on the Mac without opening DropShelf. Test with the keyboard hidden as well as visible. Verify a repeat copy and a new copy after pausing/resuming. The connection service must be alive; Android can stop services and some devices may differ in delivery of clipboard callbacks. No guarantee after force-stop, reboot, or network loss. Do not use real passwords to test. Only new clipboard events are considered; existing clipboard content is not sent on enabling.
5. For Mac → Phone, enable Mac automatic send and Android Mac → Phone. This uses the prior clipboard implementation.

### Privacy and resource policy
- Off by default; explicit per-trusted-pair opt-in, cleared on re-pair or forget.
- Event listener only while opted in and DropShelf Keyboard is the selected default IME. Listener does not poll or read on registration. Registered with the existing foreground connection service, removed when it stops or default keyboard changes. Android may still stop the process.
- Encrypted pinned-TLS local transport; no internet fallback. Locked phone, paused/standby connection, revoked/changed target, or default keyboard change blocks new automatic sends. The authorization and latest-event token are rechecked before sending. A request already on the network cannot be recalled.
- Text only, max 256 KiB; reject Android sensitive-marked clips, likely numeric OTPs, known pairing strings, and DropShelf-originated clips. The keyboard also suppresses automatic sending when a recognized password editor is active. These checks are best-effort and cannot detect every password or secret. Avoid enabling automatic sync if sensitive content might be copied.
- Coalesce rapid clipboard changes for 120 ms; bounded wait (3 s) for the separate clipboard worker; no offline backlog or persistent clipboard history. Duplicate digest window 1.5 s. Existing Mac mailbox has 45 s expiry. No typed-key logging, no keyboard network access, no dictionary. Existing manual actions remain.

## Theme
Vivid blue and navy in light/dark modes, teal connection/battery accents, violet clipboard accents, distinct file colors for PDF, photos, videos/audio and archives, blue selected-tab indicator. Original logos retained. No new animations or UI dependencies. No claim of measured RAM or battery savings.

## Validation
Java source syntax, all Android resource XML parsing, pure Java duplicate-window and connection policy tests, and three local core clipboard tests passed. Mac source, core server, transport and connection scheduling policy are unchanged. Native APK assembly, keyboard behavior, background clipboard callbacks and rendering on the Motorola remain unverified; Android SDK is unavailable in this environment. Automatic clipboard with Gboard retained is NOT implemented; Shizuku integration was not selected because its elevated access and Android version compatibility require separate review and explicit consent.
