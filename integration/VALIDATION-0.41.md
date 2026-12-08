# v0.41.0 independent update acceptance test

Prerequisite: Main DropShelf must have integrated the v0.40.0 schema-1 renderer, generic confirmed `engine.*` dispatch, trusted signed component installation and rollback. This archive is source, not a production-signed release. Do not run the standalone installer or change DropShelf.app. Android stays on 0.39.0.

New dynamic UI: Diagnostics becomes Engine health & diagnostics, with explanatory text and Check engine health. After native confirmation the existing generic handler posts `{"schema":1,"action":"engine.checkHealth"}` to the admin endpoint. HTTP 200 returns `ok: true` plus component info; `component.health ok version=0.41.0` appears in the existing diagnostic log. This only proves the local engine can respond, not end-to-end Wi-Fi or Android connectivity. No host-side action, new control kind, or schema change. The two Swift reference renderer files remain byte-identical to v0.40.0. The host must not hardcode this new action ID or UI label.

## Main host acceptance
1. Record Core build/version, active Connect version, and pairing status. Use a test installation and test files. Ensure no pending or active transfers, including Android uploads and network handoff.
2. Use the existing trusted component release signing key (for a development host, a dedicated test key pinned in that host). Never distribute the private key. Build the signed engine package using the commands below. Production updater must verify the pinned key, version floor, schema and payload hashes; follow HOST-INTEGRATION.md for activation and safety.
3. Install 0.41.0 via the main host component updater. Verify the Core version is unchanged and component version is 0.41.0. Reload the manifest on engine-generation change.
4. Confirm the new button and heading appear without editing or recompiling the host. Tap the button, confirm, and inspect Open logs for the health marker. Confirm trusted Android device and received files remain accessible; transfer a small test file both ways.
5. Verify explicit rollback to the previously verified 0.40.0 payload: new button disappears, old heading returns, pairing and files remain intact. Do not lower the ordinary update version floor to permit arbitrary older packages. Test failure-triggered rollback in the host separately (e.g. simulated launch or health-check failure in a test environment). Never deliberately break the live installation.

```sh
python3 integration/component_package.py sign --private-key /secure/path/connect-ed25519.pem --out Connect-Engine-0.41.0.zip
python3 integration/component_package.py verify --public-key /trusted/path/connect-public.pem --minimum-version 0.40.0 --package Connect-Engine-0.41.0.zip
```

The source package has no signing key, feed URL or production updater. Host integration is not present here. The standalone update.py is deliberately disabled. The Android and legacy standalone UI files are retained as source only, not updated for this test.

## Reproducible isolated tests
With OpenSSL 3, Python 3 and the extracted v0.40.0 source:
```sh
python3 tests/validate_component_cycle.py /path/to/DropShelf-Share-Beta-0.40.0
python3 -m unittest discover -s tests -p test_component_package.py -v
PYTHONPATH=tests python3 -m unittest -v test_core.CoreTest.test_dynamic_health_action test_core.CoreTest.test_component_manifest_and_action_boundary test_core.CoreTest.test_restart_resume_and_batch test_core.CoreTest.test_outgoing_and_integrity
swiftc integration/ConnectManifest.swift tests/ManifestTest.swift -o /tmp/ds41-manifest
/tmp/ds41-manifest integration/manifest-v1.json
```
All these commands passed in the Linux development environment. The cycle signs and verifies both versions with a disposable key, starts them sequentially against temporary state and checks the manifest, action, persistent phone token, certificate pin and actual received bytes on upgrade and explicit rollback. It does not exercise the real host updater, automatic rollback, native rendering, or real device networking.
