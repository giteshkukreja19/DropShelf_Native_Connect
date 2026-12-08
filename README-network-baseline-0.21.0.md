# DropShelf Connect Native / Android 0.21.0

Synchronized update for the isolated Connect beta. Based on 0.20.0 Android presentation and 0.19.0 Mac/transport source. No changes to the main DropShelf app, application IDs, Android signing/Keystore alias, Mac certificate or existing state directory.

## Install both apps

Quit DropShelf Connect Native on Mac. Extract this package, then:

```sh
cd ~/Downloads/DropShelf-Share-Beta-0.21.0
python3 update.py && python3 build_android.py
"$HOME/Library/Android/sdk/platform-tools/adb" install -r DropShelf-Connect-Android-0.21.0-debug.apk
```

Do not uninstall the previous Android app or clear its data. Stop if signing does not match. The installer keeps the previous Mac app as a backup. Confirm Mac version with:

```sh
defaults read "$HOME/Applications/DropShelf Connect Native.app/Contents/Info.plist" CFBundleShortVersionString
```

## Changes

* Pairing: 12-character, single-use code retained. An additional local UDP discovery path authenticates a nonce, service identity and TLS fingerprint with a code-derived HMAC; Bonjour remains the fallback. The code is not sent in UDP. Verify the matching PIN on both screens before accepting. The local peer port is 43831, unchanged. If saved credentials cannot be decrypted, Android reports the problem instead of silently hiding it. An explicit server rejection allows pairing again without deleting the saved record first. Revoke obsolete entries after the new pairing succeeds. Codes still require the same local network; no remote directory or Google login is used.
* Mac: independently scrolling pairing and transfer columns, stable footer, cached QR rendering, lazy receiving rows, disabled duplicate invite/send actions, nonblocking application termination, core retry and log access. File finalization hashes outside the global core lock to avoid blocking ordinary status refreshes. Actual crash cause remains unknown; no recent Mac crash report was provided.
* Background: correct notification-permission handoff, remember explicit background opt-in, and reuse an authenticated Direct Wi-Fi source interface in the foreground receiver when the activity is hidden. The app must first establish the direct connection in the foreground. Direct mode refuses other routes. Wi-Fi Direct and hotspot reservation ownership are still task-bound, and force-stop/task removal, OS process termination, battery restrictions and changes to the direct group may interrupt service. The background service does not perform independent rediscovery if the Mac address changes.
* Performance: reuse TLS connections within the server's idle timeout, larger bounded socket buffers, 4 MiB chunks retained, periodic 16 MiB disk sync checkpoints plus final sync and SHA-256 verification. The final hash is outside the global server lock with state, credential and part-file revalidation. Normal interruption recovery is retained; after abrupt power loss, the unflushed tail may need retransmission or a full restart if integrity verification fails. No new continuous-streaming protocol or measured real-device speed improvement is claimed.
* Security: pinned TLS, encrypted saved Android credentials, explicit pairing approval, file ownership checks, existing local-only route policy and opt-in clipboard handling remain. No public internet relay or automatic cellular fallback added.

## Test in this order

1. Both apps show 0.21.0. Try the existing trusted connection with both on the same Wi-Fi. If Android says not paired, generate a fresh code on Mac, scan/enter it and match the PIN. Do not remove a working old credential before confirming the new one. If discovery fails, try with a normal private Wi-Fi network rather than a direct group first.
2. Enable Stay connected in background, allow notifications, check that a persistent DropShelf notification appears, switch to another app, then send a file from Mac. For Direct Wi-Fi, first join the phone's group on Mac and verify the Direct Wi-Fi status with the phone open, then repeat.
3. Test Settings > Measure network speed and a local video transfer, with mobile data/VPN off. Compare the encrypted network probe with actual file speed to distinguish link throughput from file storage overhead. For router-free transfer, the Mac must actually join the phone's Wi-Fi Direct group or local hotspot. Automatic Mac joining remains unimplemented.
4. If the Mac freezes, click Logs if possible. If the phone crashes, capture logs after reproducing it:

```sh
open -R "$HOME/Library/Application Support/DropShelfConnectNative/core.log"
ADB="$HOME/Library/Android/sdk/platform-tools/adb"
"$ADB" logcat -d -s DropShelfConnect AndroidRuntime > "$HOME/Desktop/DropShelf-0.21.0-Android.log"
open -R "$HOME/Desktop/DropShelf-0.21.0-Android.log"
```

Review logs before sharing; logs may include device or file information. Do not share pairing codes or credentials. Mac crash reports can be found in `~/Library/Logs/DiagnosticReports`.

## Verification

Local Python TLS/core regression tests, Java transport interoperability and syntax checks are included. No Android SDK or macOS SDK is available in the development environment, so the native apps have not been compiled or tested on physical devices here. Real-world pairing, Wi-Fi Direct availability, background lifetime, UI layout and transfer performance remain to be verified.
