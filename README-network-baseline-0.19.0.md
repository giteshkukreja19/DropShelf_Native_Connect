# DropShelf Connect 0.19.0 — networking stability and Wi-Fi Direct lab

Standalone beta. The main DropShelf app, Quick Share lab, existing application identifiers, signed-debug APK identity, pairing format, certificate and stored files are unchanged. Do not uninstall or clear data. This version uses the 0.18 source with selective rollback of connection-management behavior toward the simpler 0.15 baseline; it is not a literal rollback of the 0.15 source.

## Install both apps

```sh
pkill -f 'DropShelf Connect Native.app/Contents/MacOS/' 2>/dev/null || true
python3 update.py && python3 build_android.py
"$HOME/Library/Android/sdk/platform-tools/adb" install -r DropShelf-Connect-Android-0.19.0-debug.apk
```

If APK signing differs, stop and investigate; do not uninstall. Verify Mac version:

```sh
defaults read "$HOME/Applications/DropShelf Connect Native.app/Contents/Info.plist" CFBundleShortVersionString
```

## Changes

* Normal on-link Wi-Fi and explicitly enabled private VPN routes now use the existing bounded persistent HTTP/1.1 TLS transport with the Android Network socket factory. Direct mode binds to the selected local interface address. The route is cached for three seconds when idle and kept for an active transfer unless it fails or the mode changes. No mobile-data or unbound Internet fallback. Revocation, exact TLS certificate pinning, SHA-256 checks, request framing and durable chunk acknowledgements remain enabled. The chunk size remains 4 MiB; this is not a wholesale streaming-protocol rewrite.
* A late failed heartbeat cannot invalidate more recent successful authenticated traffic. Idle failures use a 15-second minimum age and three failed checks; active transfers have a longer 25-second minimum age. Discovery does not change a healthy active route. The Mac also updates its presence timestamp when a successful response finishes. These changes reduce competing requests and false offline reports, at the cost of slower offline detection. Exact stability requires phone testing.
* Android Settings → Stay connected in background starts the notification-based service. The service owns its own LAN heartbeat and receiving worker while the app is hidden and no foreground transfer is active. It pauses/resumes a partial download when the app is opened, without duplicate receiving. It uses a time-limited wake lock during background downloads. Direct Wi-Fi mode still relies on the task's group/hotspot and activity workers; this is not guaranteed permanent background receiving in Direct mode, after task removal, after force-stop, after process death or under all Android battery policies. The service does not independently rediscover a changed Mac address while the UI is absent, and it does not fall back to VPN/mobile data. Reopen the app to rediscover the Mac if needed.
* New experimental **Start Wi-Fi Direct group (beta)** uses Android's public WifiP2pManager group-owner API. It refuses to remove a pre-existing unrelated group, and binds transfers to the new group's interface. The Mac joins the displayed SSID using the displayed passphrase as a normal Wi-Fi client. There is no automatic Mac joining or BLE implementation. The previous local-only hotspot remains a separate option. If a group cannot be established, Direct mode blocks fallback until explicitly exited. The Mac must support joining the group as a legacy client; actual compatibility is unverified.

## Test in this order

1. On ordinary Wi-Fi, send one small file each way. Then send a 500 MB video each way. Confirm whether the connection fluctuates during transfer. Check **Measure network speed** in Android Settings to compare network-only performance with file throughput.
2. Enable **Stay connected in background** and allow notifications. Switch to another app, send from the Mac, and verify receipt. Test returning to the app while a receive is active. Keep the task in Recents. Do not use force-stop as a test of background connectivity.
3. Disconnect VPN and disable mobile data. In Android Settings inside DropShelf, tap **Start Wi-Fi Direct group (beta)**. Join the displayed network from the Mac's Wi-Fi menu. If the group is available, wait for rediscovery or enter the Mac's IP shown in the Mac app (advanced fallback). Confirm Direct Wi-Fi and send a file with the router unavailable. Stop the group before rejoining the usual network. If the group cannot form or the Mac cannot join, report the error rather than enabling an Internet fallback.
4. Check connection logs after a failure:

```sh
"$HOME/Library/Android/sdk/platform-tools/adb" logcat -d -s DropShelfConnect:V AndroidRuntime:E > "$HOME/Desktop/DropShelf-0.19.0-Android.log"
open -R "$HOME/Desktop/DropShelf-0.19.0-Android.log"
```

Mac log: `~/Library/Application Support/DropShelfConnectNative/core.log`. Active Mac TCP endpoints: `lsof -nP -iTCP:43831 -sTCP:ESTABLISHED`. Inspect logs before uploading; do not share pairing codes or credentials. The port is 43831, not 8765.

## Validation and limitations

The portable core regression suite completed its functional assertions; the first run had one teardown shutdown timeout (heartbeat test). That individual test passed on rerun. The standalone Java transport compiled and completed a local TLS ping/upload/download test. Python compilation, Swift parsing and XML parsing succeeded. Full native macOS/Android builds and Android foreground service/P2P operation have not been verified here. Actual transfer speed, connection stability and the phone's group-owner compatibility need real-device testing; no guaranteed throughput is claimed. No UI redesign, BLE integration, new authentication scheme or main DropShelf integration in this update.

Android API references: https://developer.android.com/reference/android/net/wifi/p2p/WifiP2pManager and https://developer.android.com/reference/android/net/wifi/p2p/WifiP2pGroup and https://developer.android.com/develop/background-work/services/fgs/service-types
