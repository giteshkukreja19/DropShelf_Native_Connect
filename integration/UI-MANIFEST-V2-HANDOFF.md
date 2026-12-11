# Connect UI Manifest v2 — Sharing development contract 1.2.1

Status: development candidate, NOT authorized for production signing, staging or activation. Main's existing verified/staged 0.44.0 must remain byte-for-byte unchanged. Complete the outstanding 0.43 → 0.44 migration independently. This package contains no private signing material.

## Wire and package design

Sharing owns manifest contents, capability semantics, APIs, engine and standalone clients. Main owns the native renderer, compiled bindings, updater and shelf/Spark integration. No duplicate networking, pairing, trust or persistence layer in Main.

For compatibility, the outer `manifest-v1.json` and `/ui/manifest` response keep `schema:1` and the existing keys, plus optional `uiV2`. The candidate engine is 0.45.0. `uiV2` contains `schema:2`, `engineVersion`, `sections`, `pages` and `shelfActions`. The existing component envelope remains format 1, uiSchema 1, adminAPI 1, peerProtocol 1, stateFormat 1. Candidate `/component/info` advertises `uiManifestExtension:2`. No new archive member. A future signed package must cover the complete manifest and exact engine bytes as usual. Old validators which ignore optional keys can render the v1 portion. Do not bypass an installed host's strict parser or exact engine allowlist. A malformed extension must be rejected by a v2-capable verifier; absent extension means legacy layout. Do not accept a live manifest which differs structurally from the verified package manifest (compare parsed values, not reserialized bytes). Require strict UTF-8, reject duplicate JSON keys before decoding, enforce existing signed archive bounds and authenticated loopback identity. Do not accept an extension from a network response without matching it to the verified payload. The supplied Foundation validator assumes this signature/strict JSON gate has already happened; it is not a signature verifier.

The new control kind `capability` contains exactly `id`, `kind`, `capability`, `label`. No payload, URLs, arbitrary file paths, route strings, scripts, executable UI, expressions or dynamic permissions are accepted. The validated Swift reference reuses the legacy ID, label, page and control limits; it adds a fixed capability enum and exact field/action checks. The `layout` property contains placeholder text for capability rows solely to reuse legacy validation. A host must intercept these IDs through `visiblePanel` and never render the placeholder as an active control. Use the returned `Panel` and your compiled native adapter. Hide unsupported capability rows, remove empty sections/pages, and report capability absence in diagnostics. Only register capabilities with complete working bindings. A registered panel still must reflect actual connected/paused/permission state. No fake buttons. Render the legacy fallback alone if this host intentionally does not implement v2. Avoid double-rendering controls already implemented inside a legacy slot; v2-capable renderer splits these into the dedicated panels. Do not introduce another polling loop.

## Native capabilities (explicit fixed bindings)

| ID | Required engine capability | Binding and limits |
|---|---|---|
| deviceBattery | deviceTelemetryAPI >= 1 | existing `/status` devices telemetry.battery; percent 0–100 and charging bool; fresh trusted connected peer only |
| notificationCounts | deviceTelemetryAPI >= 1 | existing `/status` telemetry.notifications; max 12 app IDs/counts 1–999; no text, no OS notification access on Mac |
| remoteFiles | remoteFilesAPI >= 1 | authenticated POST `/remote-files/list` {device}, `/remote-files/request` {device,grant,file}; 50 names, five-minute expiry, one pending request, Android approval required |
| transferActivity | existing admin API 1 | `/status` pending, offers, received and cancelledTransfers; revision deltas replace only when provided; group by owner + direction + batch, never infer cancellation from disappearance; no promise of remote queue resume UI |
| transferCancellation | transferCancelAPI >= 1 | confirmed POST `/transfer-cancel` {device,batch,direction}; direction incoming/outgoing, batch from current trusted snapshot; completed files retained; refresh after acknowledgement |
| receiveStorage | receiveStorageAPI >= 1 | GET `/receive-storage`; POST `/receive-storage` using exact storage API in RECEIVE-STORAGE-1.0.15.md; native folder picker only, existing primary-client and storage safety gates |
| multiRecipient | native adapter + admin API 1 | Sharing `mac/MultiDevicePolicy.swift`; explicit selection up to 8 trusted connected devices, 1–100 user-selected regular files, separately queue each via existing `/queue`; confirmation and per-recipient result; no automatic retry of ambiguous result |
| clipboardHistory | native adapter | Sharing `mac/ClipboardHistory.swift` + ClipboardPrivacy; session-only, opt-in, explicit save, max 20 entries/16KiB each, scope per trusted device, never read clipboard in background for history, no persistent history |
| linkHandoff | native adapter | same ClipboardHistory.link validation; use current text composer/existing encrypted `/queue-text`; confirm before opening HTTPS links; no automatic execution |

Use the current verified component identity and request epoch for all asynchronous responses. Invalidate cached grants, telemetry, history scope and pending selection on engine/peer changes as applicable. Gate actions on live state; no authorization inferred from manifest presence. Use existing transfer grouping and shelf idempotency. Existing Android queue and resume remain Android-client capabilities; this contract does not claim a Mac queue scheduler or remote resume action.

## Acceptance

- Compile validator against actual Main ConnectManifest implementation; reconcile any shape differences without weakening validation.
- Register actual supported capabilities; render new rows from manifest order, not a version-specific page hardcode.
- Verify no duplicate legacy controls, correct empty/unsupported behavior, offline/pause/unpair transitions, no stale request updates.
- Use test-only manifest fixtures to validate the renderer without modifying 0.44.0 or activating 0.45.0. Review existing 0.44 migration first.
- Verify legacy fallback, package signing, version floor, activation hold, restart and pre-commit recovery before proposing 0.45 production signing. No unattended activation. Main must not copy or implement Sharing engine changes. Do not publish.

The candidate currently adds declarative presentation only. Some adapters already exist in standalone Mac but are not exported as an independent engine action; host registration requires integration of Sharing's supplied reference policies. Native host and standalone renderer integration are still pending. This is a development schema extension, not an installed update.
