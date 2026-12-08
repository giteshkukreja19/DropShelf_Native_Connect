# DropShelf Connect 0.24.0 — Assisted direct Wi-Fi joining

Both Mac and Android updated. Existing 0.22.0 Mac file actions, 0.23.0 Android presentation, pinned TLS transfer protocol, pairing and files retained. No main DropShelf changes.

## Install
Run `python3 update.py && python3 build_android.py` on your Mac after quitting the old native beta. Install `DropShelf-Connect-Android-0.24.0-debug.apk` with adb install -r. Do not uninstall.

## Test
1. Connect the already-paired Mac and Android to the same local Wi-Fi. Stop any previous direct session first. Enable background connection if desired (existing limitations remain).
2. On Mac, use Allow Wi-Fi discovery if needed, and enable Auto-join selected trusted phone if you want automatic joining during this launch. Otherwise the Mac asks you to click Join. Automatic joining only applies to the selected permanently paired device. The current Wi-Fi may be disconnected, so do not enable this during other network-dependent work.
3. On Android, Settings > Network > Connect directly. Choose the direct mode that worked in your previous test. If the original LAN stays available while Android creates the private network, the phone sends an authenticated join request and Mac attempts CoreWLAN association without manually entering the Wi-Fi password. If the original LAN disappears, or CoreWLAN lacks access, use the existing manual connection details. No Bluetooth control channel yet.
4. Wait for authenticated Direct Wi-Fi status on both devices, then test a large file and the network speed probe with mobile data/VPN disabled. The app does not alter transfer chunks or TLS logic. Direct mode retains its existing no-internet-fallback restrictions.
5. Finish transfers, stop direct mode on the phone, then use Return to previous Wi-Fi on Mac if available. This uses macOS's saved network configuration where supported; otherwise select the previous network in system Wi-Fi settings. This is explicit, not automatic restoration after each transfer. If you switched manually or restarted, use system Wi-Fi settings and Clear direct session only when appropriate.

## Security and limitations
- Protected network credentials sent over pinned TLS via the prior on-link local connection, never sent via VPN or cellular by the new client. The Mac requires a trusted device and an explicit Join or per-launch opt-in. Requests expire after 45 seconds and are consumed once; server does not persist passwords or include them in status/logs. Pairing identity still verified on the new transport. No new permissions for Android. macOS Wi-Fi discovery may require Location access.
- Join is blocked while pending transfers exist; stale partial files may require using the manual join path. The UI cannot guarantee knowledge of network use by unrelated apps. Only select auto-join if you accept temporary interruption of normal Mac Wi-Fi.
- This is an experimental assisted handoff, not universal fully automatic Wi-Fi Direct. Android may disable its original Wi-Fi when creating a group. No automatic group creation on Send, band selection, BLE discovery, independent ownership of the direct group, or seamless background guarantee added. Mac native CoreWLAN compilation/association, Android APK compilation, saved-network restoration and actual transfer speed require device testing.
- Local tests: authenticated join handoff, untrusted/temporary/VPN rejection, request consumption, transfer-busy rejection, credential non-persistence and revoked device handling; persistent TLS regression test; Swift and Java parse-only checks.
