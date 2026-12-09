# Sharing 1.2.0 / engine 0.44.0 — Main compatibility & activation

Main owns the host and updater. Sharing owns engine and Connect UI definitions. Do not rewrite sharing logic. No Main source changes supplied in this patch. Target release tag v1.2.0, asset Connect-Engine-0.44.0.zip; version is determined from the signed metadata, not the app tag. This is a preview release; preview discovery must be enabled. Confirm the actual current Main catalog supports app tags independently of engine asset names before publication.

## Signed identity and compatibility

- Existing production Ed25519 pin: `79d30f75c975d8d7e367cc1d03edf105db3476ebe977eb446efe633998a57cf6` (raw public key SHA-256).
- Component `com.boski.dropshelf.connect.engine`, engine 0.44.0.
- Format, adminAPI, peerProtocol, stateFormat, uiSchema: all 1.
- Exact canonical `release.json` SHA-256: `8e34314e8ff7479ef60a9a4d666e274fffd5b5ea6753664818115ac2270b05a2`.
- `server.py` SHA-256: `8ea92476d9d32c514cd5af18c5bf3b6dc295d78823e50be90fc35d489cbbcfd7`.
- `manifest-v1.json` SHA-256: `0839966fc4f2696dd631803a2c4d2f5c5cdb9c63e08fd4c44749290a29e7a3e4`.
- Verify production signature, exact member set, hashes, schema, floor and supported renderer before staging. Metadata digest is a rehearsal cross-check, not a substitute for signature verification.
- `/component/info` returns engineVersion, payloadSHA256, uiSchema, adminAPI, peerProtocol, stateFormat, maintenanceAPI:2, activationHoldAPI:1, receiveStorageAPI:1, clipboardAPI:2, transferCancelAPI:1, deviceStateAPI:1, remoteFilesAPI:1 and deviceTelemetryAPI:1. Treat unknown optional fields as additive; missing new fields mean no capability.
- Existing UI schema slots, bindings, actions, pages are identical to 0.43.0. No new executable UI is downloaded. The packaged manifest identity is 0.44.0. Existing hosts can render old controls if their verifier accepts 0.44.0. This does NOT expose the new native controls by itself.

## 0.43.0 → 0.44.0 migration

Reuse the verified 0.43 coordinator contract and the existing common host-launch barrier (reconcile with Main's actual implementation). Require user-initiated download/restart, finish transfers and pending pairing/clipboard work, and quit both clients. Do not activate while any engine/host is launching, connected work is in flight, or a pending transfer can resume. Quiescence reservation expires; it is not an activation authorization. If unable to guarantee an offline transition, leave staged.

Keep 0.43 package, state and cert identity, custom receive folder, transfer history, anti-downgrade floor. Acquire exclusive shared launch barrier, ensure instance lock free, write durable journal and blocked selector. Start exact verified 0.44 payload on same state with --activation-hold, fresh admin credential and fresh separate random DROPSHELF_ACTIVATION_TOKEN. Verify held state, component identity and manifest, certificate pin, paired devices and receipts. Peer and lease requests must be refused while held. If precommit fails, stop verified candidate and recover prior verified 0.43 selector without restoring stale state. Before releasing hold durably record commit intent. POST /activation/commit with authenticated admin request body {activationToken,payloadSHA256}; check response then commit selector and version floor and complete journal. After intent, any ambiguous response must recover forward with 0.44, not downgrade. Never delete lock files, blindly kill processes, overwrite received originals or reset trust. Test both host launch orders, loss of connectivity and interrupted activation before enabling general distribution. No unattended install.

## Native host capabilities required for new UI

The existing schema only supports bounded text, toggles, buttons, and known native slots. Add these capabilities within the existing `sendShelf` and `devices` slots on the Main host, using the single Sharing API, not another engine. Standalone reference is in Sharing `mac/Main.swift` (RemoteBrowserPanel, remoteCatalog, requestRemoteFile, PhoneTelemetry, devicesSlot); implement against the Main model. Do not expose a raw URL/path/command interface or arbitrary downloaded Swift. Main can ship a one-time generic renderer capability extension if desired. Do not silently advertise unsupported controls.

**Remote browse:** Admin loopback POST `/remote-files/list` with `{device:<trusted device id>}` returns `{grant,files:[{id,name}],expiresIn,pending}`. POST `/remote-files/request` with `{device,grant,file}` returns `{ok:true,request}`. Engine selects only a trusted online phone with an unexpired grant. Show names only (never local paths), bounded 50 items, expires ≤300 seconds, one pending request per device. Request is not delivery; wait for phone approval and normal incoming batch event. Treat 404 as revoked/expired, 409 as offline/paused/pending; clear state on peer/engine changes. Android owner publishes and resolves via `/v1/remote-files/*`; no host direct read of phone filesystem. Existing Android-to-Mac incoming transfer and shelf grouping applies.

**Telemetry:** Authenticated `/status` device records can include optional `telemetry` object or null. `battery:{percent:0..100,charging:bool}`, `notifications:[{app:<package id>,count:1..999}]` at most 12 app rows; optional fields, volatile 90-second expiry. Display only fresh, connected trusted peer state. Clear absent/null snapshots, pause/unpair/restart and stale results. No notification contents. No new polling timer; use existing snapshots. Android opt-in controls remain in APK.

**Other 1.1.x changes:** Android queue, resume, folder ZIP preparation and route ranking are Android client features using existing protocol. Main receives the resulting files normally. Mac multi-recipient, clipboard history and HTTPS Handoff are client-native features, not exported as new manifest actions. They do not automatically appear with the signed engine. Main may add generic host capabilities and consume existing shared API, but must not implement a competing engine, pairing database, transport or permission policy. Use a future reviewed declarative schema extension for new dynamic UI, with capability negotiation and strict allowlists.

## Verification status

Sharing's isolated migration rehearsal uses test Ed25519 keys, 0.43 state, held 0.44 startup, precommit recovery and successful commit. Production signing must occur on the user's Mac using the existing private key; supply only signed ZIP, no private key. Native Main/standalone and Android real-device acceptance, actual updater discovery, clean-install runtime and production installer signing remain separate checks. Do not claim release authorization from the isolated test.
