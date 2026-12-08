# DropShelf Connect 0.28.0 — Background connection and verified delivery
Update both Mac and Android. Existing pairing, received files, clipboard settings, and the v0.24 high-speed transport are retained. No changes to the main DropShelf app.

## Install
From this directory on the Mac:
```
python3 update.py && python3 build_android.py
"$HOME/Library/Android/sdk/platform-tools/adb" install -r DropShelf-Connect-Android-0.28.0-debug.apk
```

## Changes
- Android's user-enabled connected-device foreground service no longer stops automatically with task removal. Trusted sessions use START_STICKY and reload encrypted credentials and saved settings when Android recreates the service. Temporary sessions are not restored after process death.
- Hand off to the service immediately on leaving the activity. Coalesced Wi-Fi network callbacks trigger a recovery attempt; heartbeat timeout is bounded. When the service is in control, it can rediscover the trusted Mac on a verified local interface via a bounded UDP query followed by pinned TLS authentication. Recovered addresses are saved using the same Android Keystore credential format. Direct mode remains fail-closed if its interface is lost. No cellular or internet fallback added.
- Settings and ongoing notification show whether background is active, reconnecting, receiving, or unable to find the direct interface. Android battery settings shortcut added.
- Mac send footer tracks the exact batch returned by the local admin API and shows Delivered only once all matching offers are acknowledged. An old status snapshot cannot falsely mark a newly queued batch delivered.
- Clipboard tile and file history controls from prior updates remain unchanged. DirectTransport.java is unchanged.

## Device verification
1. Open both apps once. On Android enable Automatic receive and Background connection; allow notifications. Check the ongoing DropShelf notification.
2. Connect via Direct Wi-Fi or shared router LAN; switch Android to another app without force-stopping it. Send a file from Mac; check Android notification and Mac Delivered state. Confirm received file content.
3. Repeat with display locked for a short period and separately after a Wi-Fi interruption. For a screen-off test, choose unrestricted battery use for DropShelf if Android's settings offer it. Battery management and Doze may still suspend local network access.
4. If queued, capture `adb logcat -d -s DropShelfConnect AndroidRuntime` and `adb shell dumpsys activity services com.boski.dropshelf.connect.native.beta` while the issue occurs. Logs may contain device or network details; review before sharing.

## Limitations
Native Mac/Android build and runtime unavailable in the Linux validation environment. Java/Swift parsing, Python compilation, XML parsing and targeted core tests (outgoing integrity/batch acknowledgement, persistent TLS/revocation, local discovery/probe, clipboard isolation) passed. The Android service changes have not been exercised on a real phone. Android may stop foreground services, restrict background execution, or suspend network access in Doze. Force-stopping the app is not supported. Direct hotspot/P2P group ownership remains in the activity; task removal or process death can close it, requiring direct mode to be stopped and re-created. No claim of screen-off or 60 MB/s regression verification. Private VPN background receive is not expanded. No broad battery-exemption permission is requested.
