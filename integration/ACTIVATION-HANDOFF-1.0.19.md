# Connect 1.0.19 / signed engine 0.43.0 — Main handoff

**Scope:** Sharing supplies engine, manifest, signed package builder and standalone selector consumer. Main owns the durable activation coordinator, native renderer and shelf adapter. Do not copy a second engine implementation into Main. Do not publish yet. No private key is included.

## Shared selector (required in both hosts)

State directory: `~/Library/Application Support/DropShelfConnectNative` (confirm existing path). Keep all existing pairing, TLS identity, Received, Partial, state.json and lock files. Main atomically writes `engine-selection-v1.json` in that directory (0600, same-volume replacement, fsync file and directory). Main alone writes this selector. Example committed record:

```json
{"schema":1,"phase":"active","version":"0.43.0","digest":"<64 lowercase hex SHA256 of exact release.json bytes>"}
```

Verified package directory: `~/Library/Application Support/DropShelfConnectComponents/signed/<digest>/`, with exactly the four format-1 files (`release.json`, `release.sig`, `server.py`, `manifest-v1.json`). Pin the replacement Ed25519 key, validate signatures and hashes before execution, validate the UI manifest and require adminAPI=1, peerProtocol=1, stateFormat=1, uiSchema=1. Directories/files must be user-owned, not symlinks, not group/world writable. The standalone client now reads this pointer and re-verifies the signed files before launching/attaching. It accepts verified compatible 0.43+ engines in the 0.x series. `SharedEngineSelection.swift` is the concrete reader; the Main host may adapt it but must use the identical wire/storage contract. Preserve its existing stricter signature verifier and independently persisted version floor. No selector means legacy 0.42.0; explicit baseline record is `{"schema":1,"phase":"active","version":"0.42.0"}`. Never remove a committed selector to fall back. `phase:"blocked"` makes new standalone attachment/launch fail closed. Invalid or missing committed payload must fail closed, not start 0.42.0. Main must do likewise. Runtime `/component/info` additionally returns `payloadSHA256` and `activationHoldAPI:1`; check against signed metadata. Digest reported by the helper is a consistency check, not process attestation. Track the actual verified script/process you launch. Neither host may switch a pointer while the other can launch an obsolete helper.

## Initial 0.42 → 0.43 migration: explicitly offline, no automatic activation

0.42 has no atomic drain gate. Require user to finish all incoming/outgoing transfers and pairing/clipboard work, stop Android sharing, and quit **both** Mac clients before performing the cold migration with the Main-owned coordinator. Verify no engine process holds `instance.lock`, never delete the lock file or kill an unverified PID. Prevent legacy app relaunch during the transition. Do not infer idle solely from UI. Do not proceed if you cannot establish a safe offline transition. Keep the old verified 0.42 payload available, maintain the journal/version floor, and record a private state metadata backup (never overwrite received originals or restore stale state over new transfers). Keep the shared selector blocked and journal the transition before starting the candidate.

1. Verify the exact signed candidate with the pinned production key, including UI schema, payload hashes, version floor and native renderer compatibility. Stage into immutable digest directory. Use the existing approved Python runtime, same state path, fresh per-process admin secret and unique ready file.
2. Launch candidate with `--activation-hold` plus `DROPSHELF_ACTIVATION_TOKEN=<fresh cryptographically random URL-safe 32-byte token>`. This separate secret must never be in the descriptor, logs, manifest or persisted plaintext. A candidate starts with ordinary requests and client leases blocked indefinitely. Only authenticated `/component/info`, `/ui/manifest`, `/status`, `/maintenance/status` and commit are available. Verify `startupHeld:true`, exact payload hash, signed UI, certificate identity, expected pairing and receipt snapshots. Hold is not a live drain of the old engine. If candidate exits during this precommit phase, preserve blocked selector and perform verified recovery.
3. If checks fail **before commit intent**, stop only the verified held child, wait for lock release, recover the last known-good 0.42 selection, retain the anti-downgrade floor. No peer work was admitted by the held candidate. The isolated rehearsal verifies this path; it does not authorize unrestricted downgrade after live writes.
4. If checks pass, persist an irreversible commit-intent record and fsync it **before** releasing the hold. POST `/activation/commit` to the candidate's admin loopback endpoint with `Authorization: Bearer <admin token>` and body `{"activationToken":"<separate secret>","payloadSHA256":"<signed server.py SHA256>"}`. Verify HTTP 200 and the returned hash, then atomically publish the active selector and mark the transaction complete. A lost commit response is ambiguous: after durable intent, recover/finish with the verified 0.43 payload, never automatically downgrade to 0.42. If journal recovery cannot prove safety, block and require intervention. Main must own the coordinator lock across staging, hold, commit, recovery and release. Ordinary launchers must honor blocked selector; only the coordinator can launch in that phase.
5. Reopen both Mac clients, resume Android sharing, test attachment in both launch orders, transfer, pause/resume, unpair and cancellation. Show installed/running version 0.43.0 only after verified startup; no cosmetic version bump.

## Future live updates

Maintenance API 2 is still a short advisory reservation. It is **not** a durable shutdown authorization. Keep automatic activation off until a non-expiring drain/stop protocol, both host launch barriers, coordinator recovery, native testing and actual device tests exist. No automatic downgrade after candidate traffic: 0.42 does not enforce all cancellation tombstones introduced in 0.43, so reverting after committed writes may resurrect cancelled work. Use a fixed-forward signed engine release. Custom received folders must remain disabled in UI until both hosts support secure recorded paths outside the default received root. Clipboard acknowledgements and cancellation use existing handoffs; render from engine snapshots. Do not expose new native slots without renderer support.

## Local signing (Sharing user only)

On the Mac, from the updated Connect checkout, use the existing owner-only private key outside Git:

```bash
CONNECT_OPENSSL="$(brew --prefix openssl@3)/bin/openssl" python3 tools/engine_asset.py --private-key "$HOME/.dropshelf-connect-signing/connect-private.pem" --public-key "$HOME/.dropshelf-connect-signing/connect-public.pem"
```

Produces `Connect-Engine-0.43.0.zip` with the pinned production key. Send the package to Main for local staging, not the private key. No GitHub publish. Never overwrite a same-version signed package with different bytes.

## Validation

Sharing tests exercised signed candidate startup, wrong pin/secret rejection, hold blocking peer traffic and leases, precommit recovery, successful commit, pairing and file integrity, plus device activity, clipboard, storage and TLS regressions. Swift policy and syntax checks passed. Native CryptoKit reader compilation and real Main activation are still required. The exact latest Main source was not available to review, so the contract must be integrated and tested there. This is not an activated release.
